/**
 * Copyright (c) 2023-2026 by Takahiko Tominaga
 * This software is licensed under the MIT License (MIT).
 * For more information see LICENSE or https://opensource.org/licenses/MIT
 */

package ldbc.pool

import scala.concurrent.duration.*

import ldbc.effect.{ Concurrent, Deferred, Ref }
import ldbc.effect.syntax.*

/** An item that can live in a [[ConcurrentBag]], tracking its own borrow/return state. */
trait BagEntry[F[_]]:
  def getState:                                F[Int]
  def setState(state:       Int):              F[Unit]
  def compareAndSet(expect: Int, update: Int): F[Boolean]

object BagEntry:
  val STATE_NOT_IN_USE: Int = 0
  val STATE_IN_USE:     Int = 1
  val STATE_REMOVED:    Int = -1
  val STATE_RESERVED:   Int = -2

/**
 * A lock-free-ish concurrent bag for pooled items, inspired by HikariCP's `ConcurrentBag` and adapted to
 * the effect-generic concurrency model. Items live in a shared list scanned with a rotating start index;
 * a handoff queue hands a returned item directly to a waiter. Acquisition timeout is a `sleep` raced
 * against the handoff via `Concurrent.race`.
 */
trait ConcurrentBag[F[_], T <: BagEntry[F]]:
  def borrow(timeout: FiniteDuration): F[Option[T]]

  /** Attempts to take an available item without waiting. */
  def tryBorrow: F[Option[T]]

  def requite(item: T): F[Unit]
  def add(item:     T): F[Unit]

  /**
   * Removes an item from the bag, whether it is free, borrowed or reserved.
   *
   * @return `true` only for the caller that removed it, so that exactly one caller releases what the item holds
   */
  def remove(item: T): F[Boolean]

  /**
   * Claims a free item for background work such as validation or eviction, as HikariCP does.
   *
   * A reserved item is never handed to a borrower, so background work and borrowers never hold the same item.
   *
   * @return `true` if the item was free and is now reserved by the caller
   */
  def reserve(item: T): F[Boolean]

  /** Releases an item claimed with [[reserve]] and hands it to a waiting borrower when there is one. */
  def unreserve(item: T): F[Unit]
  def size:               F[Int]
  def values:             F[List[T]]

  /** The number of callers currently parked in [[borrow]]. */
  def waiting: F[Int]

  def close: F[Unit]

object ConcurrentBag:

  def apply[F[_], T <: BagEntry[F]]()(using F: Concurrent[F]): F[ConcurrentBag[F, T]] =
    for
      sharedList    <- Ref.of[F, List[T]](List.empty)
      handoff       <- Ref.of[F, Vector[Deferred[F, Option[T]]]](Vector.empty)
      waiters       <- Ref.of[F, Int](0)
      closed        <- Ref.of[F, Boolean](false)
      borrowCounter <- Ref.of[F, Long](0L)
    yield new ConcurrentBagImpl[F, T](sharedList, handoff, waiters, closed, borrowCounter)

  private final class ConcurrentBagImpl[F[_], T <: BagEntry[F]](
    sharedList:    Ref[F, List[T]],
    handoff:       Ref[F, Vector[Deferred[F, Option[T]]]],
    waiters:       Ref[F, Int],
    closed:        Ref[F, Boolean],
    borrowCounter: Ref[F, Long]
  )(using F: Concurrent[F])
    extends ConcurrentBag[F, T]:

    override def borrow(timeout: FiniteDuration): F[Option[T]] =
      closed.get.flatMap {
        case true  => F.pure(None)
        case false =>
          waiters
            .update(_ + 1)
            .flatMap(_ => borrowInternal(timeout))
            .flatMap(result => waiters.update(_ - 1).map(_ => result))
      }

    private def borrowInternal(timeout: FiniteDuration): F[Option[T]] =
      borrowWithBackoff(0).flatMap {
        case Some(item) => F.pure(Some(item))
        case None       => waitForHandoff(timeout)
      }

    private def borrowWithBackoff(retries: Int): F[Option[T]] =
      tryBorrowFromShared.flatMap {
        case Some(item)          => F.pure(Some(item))
        case None if retries < 3 =>
          F.sleep((1 << retries).millis).flatMap(_ => borrowWithBackoff(retries + 1))
        case None => F.pure(None)
      }

    override def tryBorrow: F[Option[T]] =
      closed.get.flatMap {
        case true  => F.pure(None)
        case false => tryBorrowFromShared
      }

    private def tryBorrowFromShared: F[Option[T]] =
      borrowCounter.modify(c => (c + 1, c)).flatMap { counter =>
        sharedList.get.flatMap { list =>
          if list.isEmpty then F.pure(None)
          else tryBorrowFromListShared(list, (counter % list.length).toInt, 0, list.length)
        }
      }

    private def tryBorrowFromListShared(list: List[T], startIdx: Int, offset: Int, size: Int): F[Option[T]] =
      if offset >= size then F.pure(None)
      else
        val item = list((startIdx + offset) % size)
        item.compareAndSet(BagEntry.STATE_NOT_IN_USE, BagEntry.STATE_IN_USE).flatMap {
          case true  => F.pure(Some(item))
          case false => tryBorrowFromListShared(list, startIdx, offset + 1, size)
        }

    /**
     * Parks until an item is handed off and claimed, or the timeout elapses.
     *
     * The slot is enqueued before the closed flag is re-checked. A borrower that passed the flag check in [[borrow]]
     * before [[close]] ran would otherwise enqueue into a queue that has already been drained, and nothing would ever
     * wake it. Re-checking here covers that ordering, while `close` covers the opposite one.
     *
     * A handed-off item is claimed with the same compare-and-set as every other borrow path, as in HikariCP. The giver
     * does not mark the item as in use, so between the handoff and this claim another borrower scanning the shared list
     * may take it; the claim then fails and the wait continues with the time that is left, instead of two borrowers
     * sharing one item. A handoff that arrives after the wait ran out is lost harmlessly for the same reason: the item
     * is still not in use and stays borrowable from the shared list.
     */
    private def waitForHandoff(timeout: FiniteDuration): F[Option[T]] =
      F.monotonic.flatMap(now => awaitHandoff(now + timeout))

    private def awaitHandoff(deadline: FiniteDuration): F[Option[T]] =
      F.monotonic.flatMap { now =>
        val remaining = deadline - now
        if remaining <= Duration.Zero then F.pure(None)
        else
          Deferred[F, Option[T]].flatMap { deferred =>
            handoff.update(_ :+ deferred).flatMap { _ =>
              closed.get.flatMap {
                case true  => drainWaiters.flatMap(_ => removeWaiter(deferred).map(_ => None))
                case false =>
                  F.race(deferred.get, F.sleep(remaining)).flatMap {
                    case Left(Some(item)) =>
                      item.compareAndSet(BagEntry.STATE_NOT_IN_USE, BagEntry.STATE_IN_USE).flatMap {
                        case true  => F.pure(Some(item))
                        case false => awaitHandoff(deadline)
                      }
                    case Left(None) => F.pure(None)
                    case Right(_)   => removeWaiter(deferred).map(_ => None)
                  }
              }
            }
          }
      }

    /** Completes every parked waiter with `None`. */
    private def drainWaiters: F[Unit] =
      handoff.getAndSet(Vector.empty).flatMap(_.traverse_(_.complete(None).attempt))

    private def removeWaiter(deferred: Deferred[F, Option[T]]): F[Unit] =
      handoff.update(_.filterNot(_ eq deferred))

    /**
     * Hands the item to the first waiter that is still there, while the item is still not in use.
     *
     * As in HikariCP, the giver does not mark the item as in use; the waiter claims it with a compare-and-set when it
     * wakes. The state is checked before each attempt, and once someone else has taken the item there is nothing left
     * to hand over. A slot whose owner has already timed out cannot be completed, so the search moves on to the next
     * one. Returns false once the queue is exhausted without finding a taker.
     */
    private def offerToWaiter(item: T): F[Boolean] =
      item.getState.flatMap {
        case BagEntry.STATE_NOT_IN_USE =>
          handoff
            .modify {
              case head +: rest => (rest, Some(head))
              case _            => (Vector.empty, None)
            }
            .flatMap {
              case None           => F.pure(false)
              case Some(deferred) =>
                deferred.complete(Some(item)).flatMap {
                  case true  => F.pure(true)
                  case false => offerToWaiter(item)
                }
            }
        case _ => F.pure(true)
      }

    override def requite(item: T): F[Unit] =
      closed.get.flatMap {
        case true  => F.unit
        case false =>
          item.getState.flatMap { state =>
            if state == BagEntry.STATE_REMOVED then F.unit
            else
              item.compareAndSet(BagEntry.STATE_IN_USE, BagEntry.STATE_NOT_IN_USE).flatMap {
                case true  => continueRequiteProcess(item)
                case false =>
                  item.getState.flatMap {
                    case BagEntry.STATE_NOT_IN_USE => continueRequiteProcess(item)
                    case BagEntry.STATE_REMOVED    => F.unit
                    case _                         => handleStateConflict(item)
                  }
              }
          }
      }

    /**
     * Publishes an item and hands it straight to a waiter when there is one.
     *
     * The item stays not in use while it is handed over, and the waiter claims it, as in [[requite]]. `waiters` is
     * incremented at the start of [[borrow]] but the waiter only enqueues itself once the non-blocking retries are
     * exhausted, so `waiting > 0` does not imply that [[offerToWaiter]] will find a target; the item is then simply
     * left in the shared list, where those retries find it.
     */
    override def add(item: T): F[Unit] =
      closed.get.flatMap {
        case true  => F.unit
        case false =>
          sharedList.update(list => distributeItem(item, list)).flatMap { _ =>
            waiters.get.flatMap { waiting =>
              if waiting > 0 then offerToWaiter(item).map(_ => ()) else F.unit
            }
          }
      }

    override def remove(item: T): F[Boolean] =
      claimForRemoval(item, List(BagEntry.STATE_NOT_IN_USE, BagEntry.STATE_IN_USE, BagEntry.STATE_RESERVED)).flatMap {
        case true  => sharedList.update(_.filterNot(_ eq item)).map(_ => true)
        case false => F.pure(false)
      }

    private def claimForRemoval(item: T, from: List[Int]): F[Boolean] =
      from match
        case Nil           => F.pure(false)
        case state :: rest =>
          item.compareAndSet(state, BagEntry.STATE_REMOVED).flatMap {
            case true  => F.pure(true)
            case false => claimForRemoval(item, rest)
          }

    override def reserve(item: T): F[Boolean] =
      item.compareAndSet(BagEntry.STATE_NOT_IN_USE, BagEntry.STATE_RESERVED)

    override def unreserve(item: T): F[Unit] =
      item.compareAndSet(BagEntry.STATE_RESERVED, BagEntry.STATE_NOT_IN_USE).flatMap {
        case true  => continueRequiteProcess(item)
        case false => F.unit
      }

    override def size: F[Int] = sharedList.get.map(_.size)

    override def values: F[List[T]] = sharedList.get

    override def waiting: F[Int] = waiters.get

    override def close: F[Unit] = closed.set(true).flatMap(_ => drainWaiters)

    private def distributeItem(item: T, list: List[T]): List[T] =
      if list.isEmpty then item :: list
      else
        val idx = Math.abs(item.hashCode()) % (list.length + 1)
        if idx == 0 then item :: list
        else
          val (front, back) = list.splitAt(idx - 1)
          front ++ (item :: back)

    private def handleStateConflict(item: T): F[Unit] =
      item.getState.flatMap {
        case BagEntry.STATE_REMOVED    => F.unit
        case BagEntry.STATE_NOT_IN_USE => F.unit
        case BagEntry.STATE_RESERVED   =>
          F.sleep(1.milli).flatMap { _ =>
            item.compareAndSet(BagEntry.STATE_RESERVED, BagEntry.STATE_NOT_IN_USE).flatMap {
              case true  => continueRequiteProcess(item)
              case false => handleStateConflict(item)
            }
          }
        case BagEntry.STATE_IN_USE =>
          item.setState(BagEntry.STATE_NOT_IN_USE).flatMap(_ => continueRequiteProcess(item))
        case unknownState =>
          F.raiseError(new IllegalStateException(s"Unknown bag entry state: $unknownState"))
      }

    private def continueRequiteProcess(item: T): F[Unit] =
      sharedList.get.flatMap { list =>
        if list.exists(_ eq item) then
          waiters.get.flatMap { waiting =>
            if waiting > 0 then offerToWaiter(item).map(_ => ()) else F.unit
          }
        else sharedList.update(l => distributeItem(item, l))
      }

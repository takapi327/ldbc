/**
 * Copyright (c) 2023-2026 by Takahiko Tominaga
 * This software is licensed under the MIT License (MIT).
 * For more information see LICENSE or https://opensource.org/licenses/MIT
 */

package ldbc.connector.pool

import scala.concurrent.duration.*

import cats.*
import cats.syntax.all.*

import cats.effect.*
import cats.effect.std.*
import cats.effect.syntax.all.*

/**
 * A high-performance concurrent data structure for managing pooled connections.
 * 
 * Inspired by HikariCP's ConcurrentBag, this implementation is adapted for 
 * Cats Effect's fiber-based concurrency model. It provides:
 * 
 * - Fast connection acquisition through optimized data structures
 * - Lock-free operations using Ref and atomic operations
 * - Connection stealing across fibers for better utilization
 * - Direct handoff between fibers to minimize latency
 * 
 * Note: Unlike HikariCP which uses ThreadLocal for per-thread caching,
 * this implementation focuses on lock-free shared structures as Cats Effect
 * fibers can migrate between threads, making ThreadLocal unsuitable.
 * 
 * @tparam F the effect type
 */
trait ConcurrentBag[F[_], T <: BagEntry[F]]:

  /**
   * Borrow an item from the bag.
   * 
   * The algorithm:
   * 1. Check fiber-local storage first (fastest path)
   * 2. Scan the shared list for available items
   * 3. Wait for an item to be returned or timeout
   * 
   * @param timeout maximum time to wait for an item
   * @return the borrowed item, or None if timeout
   */
  def borrow(timeout: FiniteDuration): F[Option[T]]

  /**
   * Return an item to the bag.
   * 
   * The algorithm:
   * 1. Try to hand off directly to waiting fibers
   * 2. Add to fiber-local storage if no waiters
   * 3. Add to shared list as last resort
   * 
   * @param item the item to return
   */
  def requite(item: T): F[Unit]

  /**
   * Add a new item to the bag.
   * 
   * @param item the item to add
   */
  def add(item: T): F[Unit]

  /**
   * Remove an item from the bag permanently, whether it is free, borrowed or reserved.
   *
   * @param item the item to remove
   * @return true only for the caller that removed it, so that exactly one caller releases what the item holds
   */
  def remove(item: T): F[Boolean]

  /**
   * Claim a free item for background work such as validation or eviction, as HikariCP does.
   *
   * A reserved item is never handed to a borrower, so background work and borrowers never hold the same item.
   *
   * @param item the item to reserve
   * @return true if the item was free and is now reserved by the caller
   */
  def reserve(item: T): F[Boolean]

  /**
   * Release an item claimed with [[reserve]] and hand it to a waiting borrower when there is one.
   *
   * @param item the item to release
   */
  def unreserve(item: T): F[Unit]

  /**
   * Get the current size of the bag.
   * 
   * @return the number of items in the bag
   */
  def waiting: F[Int]

  def size: F[Int]

  /**
   * Get all items currently in the bag.
   * 
   * @return all items in the bag
   */
  def values: F[List[T]]

  /**
   * Close the bag and prevent further operations.
   */
  def close: F[Unit]

/**
 * Entry interface for items stored in the ConcurrentBag.
 */
trait BagEntry[F[_]]:
  /**
   * Get the current state of the entry.
   */
  def getState: F[Int]

  /**
   * Set the state of the entry.
   */
  def setState(state: Int): F[Unit]

  /**
   * Atomically update the state if it matches the expected value.
   * 
   * @param expect the expected current state
   * @param update the new state to set
   * @return true if the update succeeded, false if the current state didn't match
   */
  def compareAndSet(expect: Int, update: Int): F[Boolean]

object BagEntry:
  val STATE_NOT_IN_USE: Int = 0
  val STATE_IN_USE:     Int = 1
  val STATE_REMOVED:    Int = -1
  val STATE_RESERVED:   Int = -2

object ConcurrentBag:

  /**
   * Create a new ConcurrentBag instance.
   * 
   * @tparam F the effect type
   * @tparam T the type of items stored in the bag
   * @return a new ConcurrentBag instance
   */
  def apply[F[_]: Async, T <: BagEntry[F]](): F[ConcurrentBag[F, T]] =
    for
      sharedList   <- Ref[F].of(List.empty[T])
      handoffQueue <- Queue.synchronous[F, T]
      waiters      <- Ref[F].of(0)
      closed       <- Ref[F].of(false)
      // Use a simple counter for round-robin distribution
      borrowCounter <- Ref[F].of(0L)
    yield new ConcurrentBagImpl[F, T](
      sharedList,
      handoffQueue,
      waiters,
      closed,
      borrowCounter
    )

  private class ConcurrentBagImpl[F[_]: Temporal, T <: BagEntry[F]](
    sharedList:    Ref[F, List[T]],
    handoffQueue:  Queue[F, T],
    waiters:       Ref[F, Int],
    closed:        Ref[F, Boolean],
    borrowCounter: Ref[F, Long]
  ) extends ConcurrentBag[F, T]:

    override def borrow(timeout: FiniteDuration): F[Option[T]] =
      closed.get.flatMap {
        case true  => Temporal[F].pure(None)
        case false =>
          // Track that we're waiting
          waiters.update(_ + 1) >>
            borrowInternal(timeout)
              .flatMap {
                case Some(item) =>
                  // Successfully borrowed, decrement waiters
                  waiters.update(_ - 1).as(Some(item))
                case None =>
                  // Timed out, decrement waiters
                  waiters.update(_ - 1).as(None)
              }
              .onCancel {
                // Ensure waiters is decremented on cancellation
                waiters.update(_ - 1)
              }
      }

    private def borrowInternal(timeout: FiniteDuration): F[Option[T]] =
      // Try shared list with backoff strategy
      borrowWithBackoff(0).flatMap {
        case Some(item) =>
          checkAndNotifyWaiters.as(Some(item))
        case None =>
          Temporal[F].monotonic.flatMap(now => awaitHandoff(now + timeout))
      }

    /**
     * Waits for an item to be handed off and claims it, until `deadline`.
     *
     * A handed-off item is claimed with the same compare-and-set as every other borrow path, as in HikariCP. The giver
     * does not mark the item as in use, so between the handoff and this claim another borrower scanning the shared list
     * may take it; the claim then fails and the wait continues with the time that is left, instead of two borrowers
     * sharing one item.
     */
    private def awaitHandoff(deadline: FiniteDuration): F[Option[T]] =
      Temporal[F].monotonic.flatMap { now =>
        val remaining = deadline - now
        if remaining <= Duration.Zero then Temporal[F].pure(None)
        else
          Temporal[F].race(handoffQueue.take, Temporal[F].sleep(remaining)).flatMap {
            case Left(item) =>
              item.compareAndSet(BagEntry.STATE_NOT_IN_USE, BagEntry.STATE_IN_USE).flatMap {
                case true  => Temporal[F].pure(Some(item))
                case false => awaitHandoff(deadline)
              }
            case Right(_) => Temporal[F].pure(None)
          }
      }

    /**
     * Hands the item to a parked borrower, while it is still not in use.
     *
     * As in HikariCP, the giver does not mark the item as in use; the borrower claims it in [[awaitHandoff]]. The queue
     * is synchronous, like HikariCP's `SynchronousQueue`, so the offer succeeds only when a borrower is waiting for it
     * and an item is never left in the queue for a later borrower after someone else has taken it.
     */
    private def offerToWaiter(item: T): F[Unit] =
      item.getState.flatMap {
        case BagEntry.STATE_NOT_IN_USE => handoffQueue.tryOffer(item).void
        case _                         => Temporal[F].unit
      }

    private def borrowWithBackoff(retries: Int): F[Option[T]] =
      tryBorrowFromShared.flatMap {
        case Some(item)          => Temporal[F].pure(Some(item))
        case None if retries < 3 =>
          // Exponential backoff: 1ms, 2ms, 4ms
          val backoffTime = (1 << retries).millis
          Temporal[F].sleep(backoffTime) >> borrowWithBackoff(retries + 1)
        case None => Temporal[F].pure(None)
      }

    private def tryBorrowFromShared: F[Option[T]] =
      // Use round-robin to distribute load evenly
      borrowCounter.getAndUpdate(_ + 1).flatMap { counter =>
        sharedList.get.flatMap { list =>
          if list.isEmpty then Temporal[F].pure(None)
          else
            // Start from different positions to reduce contention
            val startIdx = (counter % list.length).toInt
            tryBorrowFromListShared(list, startIdx, 0, list.length)
        }
      }

    private def tryBorrowFromListShared(list: List[T], startIdx: Int, offset: Int, size: Int): F[Option[T]] =
      if offset >= size then Temporal[F].pure(None)
      else
        val idx  = (startIdx + offset) % size
        val item = list(idx)
        item.compareAndSet(BagEntry.STATE_NOT_IN_USE, BagEntry.STATE_IN_USE).flatMap {
          case true  => Temporal[F].pure(Some(item))
          case false => tryBorrowFromListShared(list, startIdx, offset + 1, size)
        }

    private def checkAndNotifyWaiters: F[Unit] =
      waiters.get.flatMap { waiting =>
        if waiting > 1 then
          // Signal that we may have stolen another waiter's connection
          // In the real implementation, this would trigger connection creation
          Temporal[F].unit
        else Temporal[F].unit
      }

    override def requite(item: T): F[Unit] =
      closed.get.flatMap {
        case true  => Temporal[F].unit
        case false =>
          // First check if item is removed
          item.getState.flatMap { state =>
            if state == BagEntry.STATE_REMOVED then Temporal[F].unit
            else
              // Attempt atomic transition from IN_USE to NOT_IN_USE
              item.compareAndSet(BagEntry.STATE_IN_USE, BagEntry.STATE_NOT_IN_USE).flatMap {
                case true => // Successfully transitioned from IN_USE
                  continueRequiteProcess(item)
                case false =>
                  // Failed transition - could be NOT_IN_USE already or other state
                  item.getState.flatMap { currentState =>
                    currentState match {
                      case BagEntry.STATE_NOT_IN_USE =>
                        // Item already in correct state - continue with requite
                        continueRequiteProcess(item)
                      case BagEntry.STATE_REMOVED =>
                        // Item was removed, nothing to do
                        Temporal[F].unit
                      case _ =>
                        // Handle other state conflicts
                        handleStateConflict(item)
                    }
                  }
              }
          }
      }

    override def waiting: F[Int] = waiters.get

    override def add(item: T): F[Unit] =
      closed.get.flatMap {
        case true  => Temporal[F].unit
        case false =>
          // Add to shared list with distribution
          sharedList.modify { list =>
            val newList = distributeItem(item, list)
            (newList, ())
          } >>
            // Try to satisfy a waiter immediately
            waiters.get.flatMap { waiting =>
              if waiting > 0 then offerToWaiter(item) else Temporal[F].unit
            }
      }

    override def remove(item: T): F[Boolean] =
      claimForRemoval(item, List(BagEntry.STATE_NOT_IN_USE, BagEntry.STATE_IN_USE, BagEntry.STATE_RESERVED)).flatMap {
        case true  => sharedList.update(_.filterNot(_ eq item)).as(true)
        case false => Temporal[F].pure(false)
      }

    private def claimForRemoval(item: T, from: List[Int]): F[Boolean] =
      from match
        case Nil           => Temporal[F].pure(false)
        case state :: rest =>
          item.compareAndSet(state, BagEntry.STATE_REMOVED).flatMap {
            case true  => Temporal[F].pure(true)
            case false => claimForRemoval(item, rest)
          }

    override def reserve(item: T): F[Boolean] =
      item.compareAndSet(BagEntry.STATE_NOT_IN_USE, BagEntry.STATE_RESERVED)

    override def unreserve(item: T): F[Unit] =
      item.compareAndSet(BagEntry.STATE_RESERVED, BagEntry.STATE_NOT_IN_USE).flatMap {
        case true  => continueRequiteProcess(item)
        case false => Temporal[F].unit
      }

    override def size: F[Int] = sharedList.get.map(_.size)

    override def values: F[List[T]] = sharedList.get

    override def close: F[Unit] = closed.set(true)

    // Helper method to distribute items across the list to reduce contention
    private def distributeItem(item: T, list: List[T]): List[T] =
      if list.isEmpty then item :: list
      else
        // Use a simple hash of the item to determine position
        val idx = Math.abs(item.hashCode()) % (list.length + 1)
        if idx == 0 then item :: list
        else
          val (front, back) = list.splitAt(idx - 1)
          front ++ (item :: back)

    private def handleStateConflict(item: T): F[Unit] =
      item.getState.flatMap {
        case BagEntry.STATE_REMOVED =>
          // Item deleted - No action required (normal termination)
          Temporal[F].unit

        case BagEntry.STATE_NOT_IN_USE =>
          // Other fibers have already completed requite - Avoid duplicate processing
          Temporal[F].unit

        case BagEntry.STATE_RESERVED =>
          // Temporary reservation status - Please wait a short while and try again
          Temporal[F].sleep(1.milli) >>
            item.compareAndSet(BagEntry.STATE_RESERVED, BagEntry.STATE_NOT_IN_USE).flatMap {
              case true  => continueRequiteProcess(item)
              case false => handleStateConflict(item)
            }

        case BagEntry.STATE_IN_USE =>
          // Anomaly: Still in IN_USE state - Detected state inconsistency
          item.setState(BagEntry.STATE_NOT_IN_USE) >>
            continueRequiteProcess(item)

        case unknownState =>
          Temporal[F].raiseError(
            new IllegalStateException(s"Unknown bag entry state: $unknownState")
          )
      }

    private def continueRequiteProcess(item: T): F[Unit] =
      // Continue with the normal requite process after state conflict resolution
      sharedList.get.flatMap { list =>
        if list.exists(_ eq item) then
          waiters.get.flatMap { waiting =>
            if waiting > 0 then offerToWaiter(item)
            else Temporal[F].unit
          }
        else
          sharedList.modify { list =>
            val newList = distributeItem(item, list)
            (newList, ())
          }
      }

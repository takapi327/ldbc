/**
 * Copyright (c) 2023-2026 by Takahiko Tominaga
 * This software is licensed under the MIT License (MIT).
 * For more information see LICENSE or https://opensource.org/licenses/MIT
 */

package ldbc.net

/**
 * A tiny buffered-read state machine for callback/event-loop transports (e.g. the JS `net` socket).
 * Bytes pushed via [[onData]] accumulate; a [[read]] of up to `n` bytes is served immediately when
 * data is available or parked until it is. Both the immediate and the parked paths honour `n`, so a
 * read never returns more than requested. End-of-stream is signalled out of band as `None`
 * (mirroring the [[Socket]] contract), so it can never collide with a legitimate zero-length read.
 *
 * The buffer takes in only so much ahead of the reader. Once [[highWaterMark]] bytes are waiting it calls `pause`, and
 * it calls `resume` once reads have brought it back below that. On a node socket this leaves unread data in the
 * operating system's receive buffer, where TCP flow control stops the sender — the same bound a blocking socket gives
 * MySQL Connector/J, which reads through a fixed 16 KiB buffer and never takes in more than it asks for. Without it, a
 * peer that keeps sending while nothing reads grows this buffer without limit.
 *
 * Received chunks are kept as they arrived rather than joined into one array, so taking in a chunk costs nothing and a
 * read copies only the bytes it returns. Joining them made every arrival and every read copy everything still buffered.
 *
 * Not thread-safe: intended for a single-threaded event loop.
 *
 * @param highWaterMark how many buffered bytes make the buffer ask the transport to pause
 * @param pause         asks the transport to stop delivering data
 * @param resume        asks the transport to deliver data again
 */
private[net] final class ReadBuffer(
  highWaterMark: Int        = ReadBuffer.DefaultHighWaterMark,
  pause:         () => Unit = () => (),
  resume:        () => Unit = () => ()
):

  private val chunks:  scala.collection.mutable.Queue[Array[Byte]]            = scala.collection.mutable.Queue.empty
  private var offset:  Int                                                    = 0
  private var size:    Int                                                    = 0
  private var paused:  Boolean                                                = false
  private var waiter:  Option[Either[Throwable, Option[Array[Byte]]] => Unit] = None
  private var waiterN: Int                                                    = 0
  private var eof:     Boolean                                                = false
  private var error:   Option[Throwable]                                      = None
  private var closed:  Boolean                                                = false

  /** Appends received bytes, serves a parked reader if any, and pauses the transport once enough is waiting. */
  def onData(bytes: Array[Byte]): Unit =
    if bytes.nonEmpty then
      chunks.enqueue(bytes)
      size += bytes.length
    deliver()
    if !paused && size >= highWaterMark then
      paused = true
      pause()

  /** How many received bytes are waiting to be read. */
  private[net] def buffered: Int = size

  /** Marks end-of-stream and serves a parked reader (with `None`). */
  def onEof(): Unit =
    eof = true
    deliver()

  /** Records a transport error and delivers it to a parked reader. */
  def onError(e: Throwable): Unit =
    error = Some(e)
    deliver()

  /**
   * Marks the transport as locally closed (its owning [[Socket.close]] was called) and fails a parked
   * reader. Unlike [[onEof]], this does not wait for the peer's EOF: a subsequent or parked `read`
   * completes immediately with an error instead of hanging on a peer that never sends `end`.
   */
  def onClose(): Unit =
    closed = true
    deliver()

  /**
   * Requests up to `n` bytes. A `n <= 0` request completes immediately with `Some` of an empty
   * array (never confused with EOF). Otherwise the callback is served from the buffer / EOF /
   * error, or parked until data arrives. Returns a cancel action that drops a still-parked waiter.
   *
   * Only one read may be parked at a time. A second one is refused rather than allowed to displace
   * the first, which would leave the first callback unreachable and break the completion contract in
   * [[RawSocket]]; a byte stream cannot be shared between two readers in any case.
   *
   * @param n  the maximum number of bytes to return
   * @param cb invoked once with `Some(bytes)`, `None` at end of stream, or the error
   */
  def read(n: Int, cb: Either[Throwable, Option[Array[Byte]]] => Unit): () => Unit =
    error match
      case Some(e) => cb(Left(e))
      case None    =>
        if n <= 0 then cb(Right(Some(Array.emptyByteArray)))
        else if closed then cb(Left(new java.io.IOException("socket closed")))
        else if size > 0 then cb(Right(Some(takeN(n))))
        else if eof then cb(Right(None))
        else if waiter.isDefined then
          cb(Left(new IllegalStateException("another read is already in progress on this socket")))
        else
          waiterN = n
          waiter  = Some(cb)
    () => waiter = None

  /**
   * Removes and returns every buffered byte, leaving the buffer empty. Used when a transport is
   * upgraded (e.g. STARTTLS) and pre-read bytes must be handed off to the new layer.
   */
  private[net] def drainPending(): Array[Byte] = takeN(size)

  /**
   * Removes and returns up to `n` bytes from the front of the buffer, copying only those, and resumes the transport once
   * the buffer is back below [[highWaterMark]].
   */
  private def takeN(n: Int): Array[Byte] =
    val out     = new Array[Byte](math.min(n, size))
    var written = 0
    while written < out.length do
      val head  = chunks.head
      val count = math.min(head.length - offset, out.length - written)
      System.arraycopy(head, offset, out, written, count)
      written += count
      offset += count
      if offset == head.length then
        chunks.dequeue()
        offset = 0
    size -= out.length
    if paused && size < highWaterMark then
      paused = false
      resume()
    out

  /** Serves a parked reader if one is waiting and a result is available. */
  private def deliver(): Unit =
    waiter match
      case None    => ()
      case Some(w) =>
        error match
          case Some(e) =>
            waiter = None
            w(Left(e))
          case None =>
            if closed then
              waiter = None
              w(Left(new java.io.IOException("socket closed")))
            else if size > 0 then
              waiter = None
              w(Right(Some(takeN(waiterN))))
            else if eof then
              waiter = None
              w(Right(None))

private[net] object ReadBuffer:

  /** How much a socket buffers ahead of its reader: 16 KiB, the read buffer MySQL Connector/J puts over its socket. */
  val DefaultHighWaterMark: Int = 16384

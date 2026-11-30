package ecc.rs

import chisel3._
import chiseltest._

/** The computer side of a serial line, in a simulation: it drives the `rx` pin of the hardware and reads its `tx` pin, bit by bit,
  * with the same timing as a real UART (8N1, `clocksPerBit` clock cycles per bit). Every call steps the simulation clock.
  *
  * With a 100 MHz clock and 115200 baud, `clocksPerBit` is 868. A simulation uses a smaller number, then the link is faster than a
  * real one, `elapsed` counts the clock cycles so that the time on a real link can be worked out.
  */
class SerialHost(clock: Clock, rx: Bool, tx: Bool, val clocksPerBit: Int) {
  var elapsed = 0L
  clock.setTimeout(0) // sending a frame takes many cycles in which only the line is written, that is not a test that hangs
  rx.poke(true.B) // the line is 1 when idle

  def step(cycles: Int): Unit = { clock.step(cycles); elapsed += cycles }

  def sendByte(byte: Int): Unit = {
    val bits = Seq(0) ++ (0 until 8).map(i => (byte >> i) & 1) ++ Seq(1) // start bit, data with the lowest bit first, stop bit
    for (b <- bits) { rx.poke(b.B); step(clocksPerBit) }
  }

  def send(bytes: Seq[Int]): Unit = bytes.foreach(sendByte)

  /** Waits for a start bit on the line, then reads a byte. */
  def receiveByte(timeoutCycles: Int = 400000): Int = {
    var waited = 0
    while (tx.peek().litToBoolean) {
      step(1); waited += 1
      assert(waited < timeoutCycles, "the hardware did not answer")
    }
    step(clocksPerBit / 2) // the middle of the start bit
    assert(!tx.peek().litToBoolean, "the start bit is gone, a glitch on the line")
    var byte = 0
    for (i <- 0 until 8) { step(clocksPerBit); if (tx.peek().litToBoolean) byte |= 1 << i }
    step(clocksPerBit)
    assert(tx.peek().litToBoolean, "the stop bit is not 1")
    byte
  }

  def receive(count: Int): Seq[Int] = Seq.fill(count)(receiveByte())
}

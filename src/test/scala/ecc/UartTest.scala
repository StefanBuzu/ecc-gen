package ecc

import chisel3._
import chiseltest._
import org.scalatest.flatspec.AnyFlatSpec

/** The transmitter and the receiver connected by a wire. */
class UartLoop(clocksPerBit: Int) extends Module {
  val io = IO(new Bundle {
    val in = Flipped(chisel3.util.Decoupled(UInt(8.W)))
    val out = chisel3.util.Valid(UInt(8.W))
    val line = Output(Bool())
  })
  private val tx = Module(new UartTx(clocksPerBit))
  private val rx = Module(new UartRx(clocksPerBit))
  rx.io.rx := tx.io.tx
  tx.io.in <> io.in
  io.out := rx.io.out
  io.line := tx.io.tx
}

class UartTest extends AnyFlatSpec with ChiselScalatestTester {

  "UartTx and UartRx" should "carry every byte value, for several speeds" in {
    for (cpb <- Seq(4, 5, 8, 16)) {
      test(new UartLoop(cpb)) { c =>
        for (byte <- 0 until 256) {
          c.io.in.bits.poke(byte.U)
          c.io.in.valid.poke(true.B)
          var waited = 0
          while (!c.io.in.ready.peek().litToBoolean) { c.clock.step(); waited += 1 }
          c.clock.step()
          c.io.in.valid.poke(false.B)
          var got = -1
          var cycles = 0
          while (got < 0 && cycles < 20 * cpb) {
            if (c.io.out.valid.peek().litToBoolean) got = c.io.out.bits.peek().litValue.toInt
            else { c.clock.step(); cycles += 1 }
          }
          assert(got == byte, s"clocksPerBit $cpb: sent $byte, got $got")
        }
      }
    }
  }

  it should "put the bits on the line as start bit, 8 data bits with the lowest first, and a stop bit, each cpb cycles long" in {
    val cpb = 6
    test(new UartLoop(cpb)) { c =>
      c.io.line.expect(true.B, "the line is 1 when idle")
      c.io.in.bits.poke(0xa5.U) // 1010 0101: lowest bit first is 1 0 1 0 0 1 0 1
      c.io.in.valid.poke(true.B)
      c.clock.step()
      c.io.in.valid.poke(false.B)
      val expectedBits = Seq(0, 1, 0, 1, 0, 0, 1, 0, 1, 1) // start, data 0 to 7, stop
      for ((b, i) <- expectedBits.zipWithIndex; cycle <- 0 until cpb)
        assert(c.io.line.peek().litValue == b && { c.clock.step(); true }, s"bit $i (expected $b), cycle $cycle")
      c.io.line.expect(true.B, "idle again")
    }
  }

  it should "send bytes back to back, 10 bit times each" in {
    val cpb = 4
    test(new UartLoop(cpb)) { c =>
      var received = Seq.empty[Int]
      var sent = 0
      var cycles = 0
      val data = Seq.tabulate(20)(i => (i * 37 + 5) & 0xff)
      while (received.length < data.length && cycles < 5000) {
        c.io.in.valid.poke((sent < data.length).B)
        if (sent < data.length) c.io.in.bits.poke(data(sent).U)
        val fire = sent < data.length && c.io.in.ready.peek().litToBoolean
        if (c.io.out.valid.peek().litToBoolean) received :+= c.io.out.bits.peek().litValue.toInt
        c.clock.step()
        if (fire) sent += 1
        cycles += 1
      }
      assert(received == data, "all bytes come back in order")
      // 10 bit times for every byte, no gap, plus the last byte is only seen by the receiver in the middle of its stop bit
      assert(cycles >= data.length * 10 * cpb && cycles <= data.length * 10 * cpb + 6 * cpb, s"$cycles cycles for ${data.length} bytes")
    }
  }

  "UartRx" should "drop a byte with a wrong stop bit and a start bit that is too short" in {
    val cpb = 8
    test(new UartRx(cpb)) { c =>
      def line(bit: Int, cycles: Int): Boolean = {
        c.io.rx.poke(bit.B)
        var any = false
        for (_ <- 0 until cycles) { if (c.io.out.valid.peek().litToBoolean) any = true; c.clock.step() }
        any
      }
      c.io.rx.poke(true.B)
      c.clock.step(10)
      var valid = false
      // a byte whose stop bit is 0
      for (bit <- Seq(0, 1, 1, 1, 1, 1, 1, 1, 1, 0)) valid |= line(bit, cpb)
      line(1, 4 * cpb)
      assert(!valid, "a wrong stop bit means no byte")
      // a glitch of 2 cycles is not a start bit
      valid |= line(0, 2)
      valid |= line(1, 20 * cpb)
      assert(!valid, "a glitch is no byte")
      // and then a good byte is still received
      var got = -1
      for (bit <- Seq(0, 0, 1, 0, 1, 0, 1, 0, 1, 1)) {
        c.io.rx.poke(bit.B)
        for (_ <- 0 until cpb) { if (c.io.out.valid.peek().litToBoolean) got = c.io.out.bits.peek().litValue.toInt; c.clock.step() }
      }
      for (_ <- 0 until 2 * cpb) { if (c.io.out.valid.peek().litToBoolean) got = c.io.out.bits.peek().litValue.toInt; c.clock.step() }
      assert(got == 0xaa, s"got $got") // data bits 0 to 7 are 0 1 0 1 0 1 0 1: 0xaa
    }
  }
}

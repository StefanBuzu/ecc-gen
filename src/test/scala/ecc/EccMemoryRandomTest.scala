package ecc

import chisel3._
import chiseltest._
import org.scalatest.flatspec.AnyFlatSpec

import scala.util.Random

/** Co-simulation of the ECC memory: random writes, error injections and reads,
  * all at the same time, compared cycle by cycle with a software memory that
  * stores the code words computed by [[HammingModel]].
  *
  * Errors are not repaired between the operations, so several flips can pile up
  * in one word. That also checks the cases with two and more flipped bits.
  */
class EccMemoryRandomTest extends AnyFlatSpec with ChiselScalatestTester {
  import EccMemoryDriver._

  /** Expects the read port to show what the model decodes from `stored` */
  def expectRead(dut: EccMemory, addr: Int, stored: BigInt, msg: String): Unit = {
    val expected = HammingModel.decode(dut.code, stored)
    dut.io.rdAddr.poke(addr.U)
    dut.io.rdData.data.expect(expected.data.U, msg)
    dut.io.rdData.corrected.expect(expected.corrected.B, msg)
    dut.io.rdData.uncorrectable.expect(expected.uncorrectable.B, msg)
    dut.io.rdData.syndrome.expect(expected.syndrome.U, msg)
  }

  for (secded <- Seq(false, true); (depth, width) <- Seq((4, 8), (8, 32), (5, 11))) {
    val kind = if (secded) "SECDED" else "SEC"

    s"EccMemory $depth x $width ($kind)" should "behave like the model under random writes, injections and reads" in {
      test(new EccMemory(depth, width, secded)) { dut =>
        val rnd = new Random(depth * 1000 + width + (if (secded) 1 else 0))
        val code = dut.code

        // fill every word first, the memory has no defined content before that
        val model = Array.fill(depth)(BigInt(0))
        for (addr <- 0 until depth) {
          val data = BigInt(width, rnd)
          write(dut, addr, data)
          model(addr) = HammingModel.encode(code, data)
        }

        for (cycle <- 0 until 400) {
          val wrEn = rnd.nextInt(4) == 0
          val wrAddr = rnd.nextInt(depth)
          val wrData = BigInt(width, rnd)
          val injectEn = rnd.nextInt(3) == 0
          val injectAddr = rnd.nextInt(depth)
          val mask = BigInt(1) << rnd.nextInt(code.codeWidth)
          val rdAddr = rnd.nextInt(depth)

          dut.io.wrEn.poke(wrEn.B)
          dut.io.wrAddr.poke(wrAddr.U)
          dut.io.wrData.poke(wrData.U)
          dut.io.injectEn.poke(injectEn.B)
          dut.io.injectAddr.poke(injectAddr.U)
          dut.io.injectMask.poke(mask.U)

          // before the clock edge the read port still shows the old content
          expectRead(dut, rdAddr, model(rdAddr), s"cycle $cycle, address $rdAddr")
          dut.clock.step()

          // a write wins over an injection in the same cycle
          if (wrEn) model(wrAddr) = HammingModel.encode(code, wrData)
          else if (injectEn) model(injectAddr) = model(injectAddr) ^ mask
        }

        dut.io.wrEn.poke(false.B)
        dut.io.injectEn.poke(false.B)
        for (addr <- 0 until depth) expectRead(dut, addr, model(addr), s"final content, address $addr")
      }
    }
  }

  "EccMemory (SECDED)" should "let two separate errors pile up until the word is uncorrectable" in {
    test(new EccMemory(2, 8, secded = true)) { dut =>
      write(dut, 0, 0x69)
      inject(dut, 0, 0x0004)
      dut.io.rdAddr.poke(0.U)
      dut.io.rdData.data.expect(0x69.U)
      dut.io.rdData.corrected.expect(true.B)

      // reading does not repair the stored word, so the first error is still there
      dut.clock.step(5)
      inject(dut, 0, 0x0040)
      dut.io.rdData.uncorrectable.expect(true.B)
      dut.io.rdData.corrected.expect(false.B)
    }
  }

  it should "see a clean word again when the same bit is flipped twice" in {
    test(new EccMemory(2, 8, secded = true)) { dut =>
      write(dut, 1, 0x2d)
      inject(dut, 1, 0x0020)
      inject(dut, 1, 0x0020)
      expectClean(dut, 1, 0x2d)
    }
  }
}

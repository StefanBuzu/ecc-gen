package ecc.rs

import chisel3._
import chiseltest._
import org.scalatest.flatspec.AnyFlatSpec

/** Wrapper that exposes the three field blocks as ports. */
class GfBlocks(val m: Int, val constant: Int) extends Module {
  val gf = new GaloisField(m)
  val io = IO(new Bundle {
    val a = Input(UInt(m.W))
    val b = Input(UInt(m.W))
    val product = Output(UInt(m.W))
    val constProduct = Output(UInt(m.W))
    val inverse = Output(UInt(m.W))
  })
  io.product := GfHardware.mul(gf, io.a, io.b)
  io.constProduct := GfHardware.constMul(gf, constant, io.a)
  io.inverse := GfHardware.inv(gf, io.a)
}

class GfHardwareTest extends AnyFlatSpec with ChiselScalatestTester {

  "GfHardware.mul" should "match the software field for every pair of GF(2^4)" in {
    test(new GfBlocks(4, 0)) { c =>
      val gf = c.gf
      for (a <- 0 until gf.size; b <- 0 until gf.size) {
        c.io.a.poke(a.U)
        c.io.b.poke(b.U)
        c.io.product.expect(gf.mul(a, b).U, s"$a * $b")
      }
    }
  }

  it should "match the software field for every pair of GF(2^3) and GF(2^5)" in {
    for (m <- Seq(3, 5)) test(new GfBlocks(m, 0)) { c =>
      for (a <- 0 until c.gf.size; b <- 0 until c.gf.size) {
        c.io.a.poke(a.U)
        c.io.b.poke(b.U)
        c.io.product.expect(c.gf.mul(a, b).U, s"m=$m $a * $b")
      }
    }
  }

  it should "match the software field on random pairs of GF(2^8)" in {
    val rnd = new scala.util.Random(1)
    test(new GfBlocks(8, 0)) { c =>
      for (_ <- 0 until 2000) {
        val a = rnd.nextInt(256)
        val b = rnd.nextInt(256)
        c.io.a.poke(a.U)
        c.io.b.poke(b.U)
        c.io.product.expect(c.gf.mul(a, b).U, s"$a * $b")
      }
    }
  }

  "GfHardware.constMul" should "match the variable multiplier for every constant and operand in GF(2^4)" in {
    for (constant <- 0 until 16) test(new GfBlocks(4, constant)) { c =>
      for (a <- 0 until 16) {
        c.io.a.poke(a.U)
        c.io.constProduct.expect(c.gf.mul(constant, a).U, s"$constant * $a")
      }
    }
  }

  it should "match for some constants of GF(2^8)" in {
    for (constant <- Seq(2, 3, 29, 142, 255)) test(new GfBlocks(8, constant)) { c =>
      for (a <- 0 until 256) {
        c.io.a.poke(a.U)
        c.io.constProduct.expect(c.gf.mul(constant, a).U, s"$constant * $a")
      }
    }
  }

  "GfHardware.inv" should "give the inverse for every non-zero element and 0 for 0" in {
    for (m <- Seq(3, 4, 8)) test(new GfBlocks(m, 0)) { c =>
      c.io.a.poke(0.U)
      c.io.inverse.expect(0.U)
      for (a <- 1 until c.gf.size) {
        c.io.a.poke(a.U)
        c.io.inverse.expect(c.gf.inv(a).U, s"m=$m a=$a")
      }
    }
  }
}

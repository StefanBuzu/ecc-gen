package ecc.rs

import chisel3._
import chisel3.util.Cat

/** Combinational Galois field arithmetic as hardware.
  *
  * All operands are UInt(m.W). The constants (the primitive polynomial, the table
  * for the inverse, the columns of a constant multiplier) are computed at
  * elaboration time by the plain Scala [[GaloisField]].
  */
object GfHardware {

  /** XOR of all terms, the sum in GF(2^m). Zero for an empty list. */
  def sum(gf: GaloisField, terms: Seq[UInt]): UInt =
    if (terms.isEmpty) 0.U(gf.m.W) else terms.reduce(_ ^ _)

  /** a * b for two variable operands: one AND-XOR row for every bit of a.
    *
    * Row i adds b * x^i mod p(x), if bit i of a is set. Multiplying by x is a shift
    * and, when the top bit falls out, an XOR with the polynomial without its x^m term.
    */
  def mul(gf: GaloisField, a: UInt, b: UInt): UInt = {
    val m = gf.m
    val low = gf.polynomial & (gf.size - 1)
    var shifted = b
    val rows = for (i <- 0 until m) yield {
      val row = Mux(a(i), shifted, 0.U(m.W))
      val carry = shifted(m - 1)
      shifted = Cat(shifted(m - 2, 0), 0.U(1.W)) ^ Mux(carry, low.U(m.W), 0.U(m.W))
      row
    }
    rows.reduce(_ ^ _)
  }

  /** c * x for a constant c. This is a linear map on the bits, so it is a small XOR network. */
  def constMul(gf: GaloisField, c: Int, x: UInt): UInt = {
    val m = gf.m
    if (c == 0) 0.U(m.W)
    else if (c == 1) x
    else {
      // column i is c * alpha^i expressed in bits: the image of bit i
      val columns = (0 until m).map(i => gf.mul(c, 1 << i))
      val bits = (0 until m).map { j =>
        val inputs = (0 until m).filter(i => ((columns(i) >> j) & 1) == 1).map(i => x(i))
        if (inputs.isEmpty) false.B else inputs.reduce(_ ^ _)
      }
      VecInit(bits).asUInt
    }
  }

  /** 1 / x as a table. The inverse of 0 is defined as 0 here, callers check for zero. */
  def inv(gf: GaloisField, x: UInt): UInt =
    VecInit((0 until gf.size).map(v => (if (v == 0) 0 else gf.inv(v)).U(gf.m.W)))(x)
}

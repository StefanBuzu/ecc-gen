package ecc.rs

/** The finite field GF(2^m) for 2 <= m <= 8, built from a primitive polynomial.
  *
  * Elements are the integers 0 until 2^m. Addition is XOR. Multiplication uses
  * logarithm tables: every non-zero element is a power of alpha, the root of the
  * primitive polynomial.
  *
  * This is plain Scala. The Reed-Solomon generator uses it at elaboration time to
  * compute constants, and the software reference model uses it for decoding.
  */
final class GaloisField(val m: Int) {
  require(m >= 2 && m <= 8, s"GF(2^$m) is not supported, use 2 <= m <= 8")

  /** Number of field elements. */
  val size: Int = 1 << m

  /** Order of the multiplicative group, which is also the length of a Reed-Solomon code word. */
  val order: Int = size - 1

  /** The primitive polynomial, with the x^m term included. */
  val polynomial: Int = GaloisField.primitivePolynomials(m)

  /** exp(i) = alpha^i, repeated twice so that products need no modulo. */
  val exp: Array[Int] = new Array[Int](2 * order)

  /** log(x) = i such that alpha^i = x. log(0) is not defined. */
  val log: Array[Int] = new Array[Int](size)

  locally {
    var x = 1
    for (i <- 0 until order) {
      exp(i) = x
      log(x) = i
      x <<= 1
      if ((x & size) != 0) x ^= polynomial
    }
    for (i <- order until 2 * order) exp(i) = exp(i - order)
  }

  def add(a: Int, b: Int): Int = a ^ b

  def mul(a: Int, b: Int): Int = if (a == 0 || b == 0) 0 else exp(log(a) + log(b))

  def div(a: Int, b: Int): Int = {
    require(b != 0, "division by zero in a finite field")
    if (a == 0) 0 else exp(log(a) - log(b) + order)
  }

  def inv(a: Int): Int = div(1, a)

  /** alpha^e, for any integer e (also negative). */
  def alphaPow(e: Int): Int = exp(((e % order) + order) % order)

  /** a^e for a non-negative exponent. */
  def pow(a: Int, e: Int): Int = {
    require(e >= 0)
    if (e == 0) 1 else if (a == 0) 0 else alphaPow((log(a).toLong * e % order).toInt)
  }

  /** Evaluates a polynomial at x. The coefficient at index i belongs to x^i. */
  def polyEval(p: Seq[Int], x: Int): Int =
    p.foldRight(0)((c, acc) => add(mul(acc, x), c))
}

object GaloisField {

  /** One primitive polynomial per field size, as a bit mask with the x^m term. */
  val primitivePolynomials: Map[Int, Int] = Map(
    2 -> 0x7, // x^2 + x + 1
    3 -> 0xB, // x^3 + x + 1
    4 -> 0x13, // x^4 + x + 1
    5 -> 0x25, // x^5 + x^2 + 1
    6 -> 0x43, // x^6 + x + 1
    7 -> 0x89, // x^7 + x^3 + 1
    8 -> 0x11D // x^8 + x^4 + x^3 + x^2 + 1
  )
}

package ecc.rs

/** Parameters and layout of a Reed-Solomon code over GF(2^m).
  *
  * A code word has n = 2^m - 1 symbols of m bits. It corrects up to t wrong symbols
  * and carries 2t parity symbols, so k = n - 2t data symbols. The code word is a
  * polynomial: the coefficient of x^i is symbol i. The parity symbols are symbols
  * 0 until 2t, the data symbols follow (a systematic code).
  *
  * @param firstRoot the generator polynomial has the roots alpha^firstRoot ... alpha^(firstRoot + 2t - 1)
  */
case class RsCode(m: Int, t: Int, firstRoot: Int = 1) {
  val gf = new GaloisField(m)
  val n: Int = gf.order
  val parity: Int = 2 * t
  val k: Int = n - parity
  require(t >= 1, "the code must correct at least one symbol")
  require(k >= 1, s"RS($n, $k) leaves no room for data, use a smaller t")

  /** The generator polynomial, lowest coefficient first. */
  val generator: Seq[Int] =
    (0 until parity).foldLeft(Seq(1)) { (g, i) =>
      val root = gf.alphaPow(firstRoot + i)
      Seq.tabulate(g.length + 1) { j =>
        (if (j > 0) g(j - 1) else 0) ^ (if (j < g.length) gf.mul(root, g(j)) else 0)
      }
    }

  /** The parity symbols of a data word: (data(x) * x^2t) mod g(x), by long division. */
  def parityOf(data: Seq[Int]): Seq[Int] = {
    require(data.length == k)
    val rem = Array.fill(parity)(0)
    for (d <- data.reverse) {
      val feedback = d ^ rem(parity - 1)
      for (j <- parity - 1 to 1 by -1) rem(j) = rem(j - 1) ^ gf.mul(feedback, generator(j))
      rem(0) = gf.mul(feedback, generator(0))
    }
    rem.toSeq
  }

  /** parityMatrix(i)(j): parity symbol j caused by data symbol i. The code is linear over GF(2^m), so
    * the parity of a data word is the sum over i of data(i) times this constant.
    */
  lazy val parityMatrix: Seq[Seq[Int]] =
    Seq.tabulate(k)(i => parityOf(Seq.tabulate(k)(j => if (j == i) 1 else 0)))

  override def toString: String = s"RS($n,$k) over GF(2^$m), corrects $t symbols"
}

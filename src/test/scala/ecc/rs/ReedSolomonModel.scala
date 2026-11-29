package ecc.rs

/** Result of decoding a Reed-Solomon code word.
  *
  * @param data          the (corrected) data symbols
  * @param codeword      the (corrected) code word
  * @param errors        number of symbols that were corrected
  * @param positions     the positions of the corrected symbols
  * @param uncorrectable the decoder gave up: more errors than it can correct
  */
case class RsResult(data: Seq[Int], codeword: Seq[Int], errors: Int, positions: Seq[Int], uncorrectable: Boolean)

/** Software reference model of a Reed-Solomon code over GF(2^m).
  *
  * A code word has n = 2^m - 1 symbols of m bits each, of which k = n - 2t are
  * data. The code corrects up to t wrong symbols. A symbol is wrong if any of
  * its m bits is wrong, so a burst of bit errors costs only a few symbols.
  *
  * Layout: the code word is a polynomial with the coefficient of x^i at index i.
  * The 2t parity symbols are at index 0 until 2t, the data symbols after them
  * (a systematic code).
  *
  * @param firstRoot the first consecutive root of the generator polynomial, alpha^firstRoot
  */
final class ReedSolomonModel(val m: Int, val t: Int, val firstRoot: Int = 1) {
  val gf = new GaloisField(m)
  val n: Int = gf.order
  val parity: Int = 2 * t
  val k: Int = n - parity
  require(t >= 1, "the code must correct at least one symbol")
  require(k >= 1, s"RS(${n}, ${k}) leaves no room for data, use a smaller t")

  /** g(x) = (x - alpha^b)(x - alpha^(b+1)) ... (x - alpha^(b+2t-1)), lowest coefficient first. */
  val generator: Seq[Int] =
    (0 until parity).foldLeft(Seq(1)) { (g, i) =>
      val root = gf.alphaPow(firstRoot + i)
      // multiply g(x) by (x + root); in GF(2^m) subtraction is the same as addition
      Seq.tabulate(g.length + 1) { j =>
        (if (j > 0) g(j - 1) else 0) ^ (if (j < g.length) gf.mul(root, g(j)) else 0)
      }
    }

  /** Systematic encoder: parity = (data(x) * x^2t) mod g(x), computed as a shift register division. */
  def encode(data: Seq[Int]): Seq[Int] = {
    require(data.length == k, s"expected $k data symbols, got ${data.length}")
    require(data.forall(d => d >= 0 && d < gf.size), s"symbols must be below ${gf.size}")
    val rem = Array.fill(parity)(0)
    // the highest data symbol enters first
    for (d <- data.reverse) {
      val feedback = d ^ rem(parity - 1)
      for (j <- parity - 1 to 1 by -1) rem(j) = rem(j - 1) ^ gf.mul(feedback, generator(j))
      rem(0) = gf.mul(feedback, generator(0))
    }
    rem.toSeq ++ data
  }

  /** The 2t syndromes S_j = r(alpha^(b+j)). All zero if and only if r is a code word. */
  def syndromes(received: Seq[Int]): Seq[Int] = {
    require(received.length == n, s"expected $n symbols, got ${received.length}")
    Seq.tabulate(parity)(j => gf.polyEval(received, gf.alphaPow(firstRoot + j)))
  }

  def isCodeword(word: Seq[Int]): Boolean = syndromes(word).forall(_ == 0)
}

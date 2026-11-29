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

  /** Berlekamp-Massey: finds the shortest shift register (the error locator polynomial)
    * that generates the syndrome sequence. Returns the polynomial, lowest coefficient
    * first, together with its length L, which is the number of errors it locates.
    */
  def berlekampMassey(s: Seq[Int]): (Seq[Int], Int) = {
    var c = Array.fill(parity + 1)(0) // current locator
    var b = Array.fill(parity + 1)(0) // locator before the last length change
    c(0) = 1
    b(0) = 1
    var len = 0 // L
    var shift = 1 // distance to the last length change
    var lastDiscrepancy = 1
    for (i <- 0 until parity) {
      // discrepancy: how far the current locator is from predicting S_i
      var d = s(i)
      for (j <- 1 to len) d ^= gf.mul(c(j), s(i - j))
      if (d == 0) {
        shift += 1
      } else {
        val before = c.clone()
        val scale = gf.div(d, lastDiscrepancy)
        for (j <- 0 to parity - shift) c(j + shift) ^= gf.mul(scale, b(j))
        if (2 * len <= i) {
          len = i + 1 - len
          b = before
          lastDiscrepancy = d
          shift = 1
        } else {
          shift += 1
        }
      }
    }
    (c.toSeq.take(len + 1), len)
  }

  /** Decodes a received word of n symbols.
    *
    * Steps: syndromes, Berlekamp-Massey for the error locator, Chien search for the
    * error positions, Forney's formula for the error values. If the word cannot be
    * explained by at most t errors the result is flagged uncorrectable. With more than
    * t errors the decoder can also land on a different valid code word: it cannot
    * detect that, no Reed-Solomon decoder can.
    */
  def decode(received: Seq[Int]): RsResult = {
    def failed = RsResult(received.drop(parity), received, 0, Nil, uncorrectable = true)

    val s = syndromes(received)
    if (s.forall(_ == 0)) return RsResult(received.drop(parity), received, 0, Nil, uncorrectable = false)

    val (lambda, len) = berlekampMassey(s)
    if (len > t || lambda.last == 0) return failed

    // Chien search: position i is in error if lambda(alpha^-i) = 0
    val positions = (0 until n).filter(i => gf.polyEval(lambda, gf.alphaPow(-i)) == 0)
    if (positions.length != len) return failed

    // error evaluator: omega(x) = S(x) * lambda(x) mod x^2t
    val omega = Seq.tabulate(parity) { j =>
      (0 to j).foldLeft(0)((acc, i) => acc ^ (if (i < lambda.length) gf.mul(lambda(i), s(j - i)) else 0))
    }
    // formal derivative in characteristic 2: only the odd-power terms survive
    val lambdaDerivative = Seq.tabulate(lambda.length - 1)(i => if ((i + 1) % 2 == 1) lambda(i + 1) else 0)

    // Forney: e = X^(1-b) * omega(X^-1) / lambda'(X^-1), with X = alpha^pos
    val values = positions.map { pos =>
      val xInv = gf.alphaPow(-pos)
      val denominator = gf.polyEval(lambdaDerivative, xInv)
      if (denominator == 0) None
      else Some(gf.mul(gf.alphaPow(pos * (1 - firstRoot)), gf.div(gf.polyEval(omega, xInv), denominator)))
    }
    if (values.exists(_.isEmpty)) return failed
    val corrected = positions.zip(values.flatten).foldLeft(received) { case (word, (pos, value)) =>
      word.updated(pos, word(pos) ^ value)
    }
    // a successful correction always ends in a valid code word
    if (!isCodeword(corrected)) return failed
    RsResult(corrected.drop(parity), corrected, positions.length, positions, uncorrectable = false)
  }
}

package ecc.rs

import org.scalatest.flatspec.AnyFlatSpec

import scala.util.Random

class ReedSolomonDecoderTest extends AnyFlatSpec {

  private def randomData(rs: ReedSolomonModel, rnd: Random): Seq[Int] =
    Seq.fill(rs.k)(rnd.nextInt(rs.gf.size))

  /** Adds the given non-zero error values at the given positions. */
  private def corrupt(word: Seq[Int], errors: Map[Int, Int]): Seq[Int] =
    errors.foldLeft(word) { case (w, (pos, e)) => w.updated(pos, w(pos) ^ e) }

  /** Decoding must restore the original word, and report exactly the injected errors. */
  private def assertCorrects(rs: ReedSolomonModel, original: Seq[Int], errors: Map[Int, Int], label: String): Unit = {
    val result = rs.decode(corrupt(original, errors))
    assert(!result.uncorrectable, s"$label: flagged uncorrectable, errors=$errors")
    assert(result.codeword == original, s"$label: wrong code word, errors=$errors")
    assert(result.data == original.drop(rs.parity), s"$label: wrong data, errors=$errors")
    assert(result.errors == errors.size, s"$label: error count, errors=$errors")
    assert(result.positions.toSet == errors.keySet, s"$label: positions, errors=$errors")
  }

  "Berlekamp-Massey" should "give the locator 1 when all syndromes are zero" in {
    val rs = new ReedSolomonModel(4, 2)
    val (lambda, len) = rs.berlekampMassey(Seq.fill(rs.parity)(0))
    assert(len == 0 && lambda == Seq(1))
  }

  it should "find a locator of degree equal to the number of errors" in {
    val rs = new ReedSolomonModel(4, 2)
    val cw = rs.encode(Seq.tabulate(rs.k)(_ + 1))
    val one = rs.berlekampMassey(rs.syndromes(corrupt(cw, Map(5 -> 7))))
    assert(one._2 == 1)
    val two = rs.berlekampMassey(rs.syndromes(corrupt(cw, Map(3 -> 1, 9 -> 12))))
    assert(two._2 == 2)
  }

  "ReedSolomonModel.decode" should "leave a clean code word alone" in {
    val rnd = new Random(10)
    for ((m, t) <- Seq((3, 1), (4, 2), (5, 3), (8, 8))) {
      val rs = new ReedSolomonModel(m, t)
      for (_ <- 0 until 20) {
        val cw = rs.encode(randomData(rs, rnd))
        val r = rs.decode(cw)
        assert(!r.uncorrectable && r.errors == 0 && r.codeword == cw && r.positions.isEmpty)
      }
    }
  }

  it should "correct every single-symbol error in RS(15,11), for every position and value" in {
    val rnd = new Random(11)
    val rs = new ReedSolomonModel(4, 2)
    for (_ <- 0 until 5) {
      val cw = rs.encode(randomData(rs, rnd))
      for (pos <- 0 until rs.n; e <- 1 until rs.gf.size) assertCorrects(rs, cw, Map(pos -> e), "single")
    }
  }

  it should "correct every double-symbol error in RS(15,11), for every pair of positions and values" in {
    val rnd = new Random(12)
    val rs = new ReedSolomonModel(4, 2)
    for (_ <- 0 until 3) {
      val cw = rs.encode(randomData(rs, rnd))
      for (p1 <- 0 until rs.n; p2 <- p1 + 1 until rs.n; e1 <- 1 until rs.gf.size; e2 <- 1 until rs.gf.size)
        assertCorrects(rs, cw, Map(p1 -> e1, p2 -> e2), "double")
    }
  }

  it should "correct every error pattern up to t symbols in RS(7,3), for every message" in {
    val rs = new ReedSolomonModel(3, 2)
    for (a <- 0 until 8; b <- 0 until 8; c <- 0 until 8) {
      val cw = rs.encode(Seq(a, b, c))
      assertCorrects(rs, cw, Map.empty, "none")
      for (p <- 0 until rs.n; e <- 1 until 8) assertCorrects(rs, cw, Map(p -> e), "single")
      for (p1 <- 0 until rs.n; p2 <- p1 + 1 until rs.n; e1 <- 1 until 8; e2 <- 1 until 8)
        assertCorrects(rs, cw, Map(p1 -> e1, p2 -> e2), "double")
    }
  }

  it should "correct up to t random errors for several field sizes, correction capabilities and first roots" in {
    val rnd = new Random(13)
    for ((m, t, b) <- Seq((3, 1, 1), (4, 1, 1), (4, 3, 1), (4, 3, 0), (5, 3, 1), (5, 4, 2), (6, 5, 1), (8, 4, 1), (8, 8, 1), (8, 8, 0))) {
      val rs = new ReedSolomonModel(m, t, b)
      for (_ <- 0 until 150) {
        val cw = rs.encode(randomData(rs, rnd))
        val count = rnd.nextInt(t + 1)
        val positions = rnd.shuffle((0 until rs.n).toList).take(count)
        val errors = positions.map(p => p -> (1 + rnd.nextInt(rs.gf.size - 1))).toMap
        assertCorrects(rs, cw, errors, s"RS($m,$t,$b)")
      }
    }
  }

  it should "correct a burst of bit errors that hits two adjacent symbols" in {
    // in RS(15,11) a symbol has 4 bits, so two adjacent symbols hold a burst of up to 8 bits
    val rnd = new Random(14)
    val rs = new ReedSolomonModel(4, 2)
    for (_ <- 0 until 300) {
      val cw = rs.encode(randomData(rs, rnd))
      val start = rnd.nextInt(rs.n - 1)
      // any non-zero bit pattern in each of the two symbols, at least one bit wrong in each
      val e1 = 1 + rnd.nextInt(15)
      val e2 = 1 + rnd.nextInt(15)
      assertCorrects(rs, cw, Map(start -> e1, start + 1 -> e2), "burst")
    }
  }

  it should "never return a wrong word without a flag unless it is another valid code word, with more than t errors" in {
    val rnd = new Random(15)
    val rs = new ReedSolomonModel(4, 2)
    var flagged = 0
    var miscorrected = 0
    for (_ <- 0 until 2000) {
      val cw = rs.encode(randomData(rs, rnd))
      val count = rs.t + 1 + rnd.nextInt(3) // 3 to 5 wrong symbols
      val positions = rnd.shuffle((0 until rs.n).toList).take(count)
      val errors = positions.map(p => p -> (1 + rnd.nextInt(15))).toMap
      val r = rs.decode(corrupt(cw, errors))
      if (r.uncorrectable) flagged += 1
      else {
        // the decoder claims success: the result must at least be a valid code word, and it cannot be the original
        assert(rs.isCodeword(r.codeword))
        assert(r.codeword != cw)
        miscorrected += 1
      }
    }
    // both outcomes happen: most of the time the decoder notices, sometimes it is fooled
    assert(flagged > 0)
    assert(flagged + miscorrected == 2000)
  }

  it should "give back the data symbols in the result" in {
    val rs = new ReedSolomonModel(4, 2)
    val data = Seq.tabulate(rs.k)(i => (i * 3 + 1) % 16)
    val cw = rs.encode(data)
    val result = rs.decode(corrupt(cw, Map(0 -> 9, 14 -> 5)))
    assert(result.data == data)
  }
}

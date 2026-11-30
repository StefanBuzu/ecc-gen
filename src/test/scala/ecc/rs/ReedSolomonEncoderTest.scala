package ecc.rs

import org.scalatest.flatspec.AnyFlatSpec

import scala.util.Random

class ReedSolomonEncoderTest extends AnyFlatSpec {

  private def randomData(model: ReedSolomonModel, rnd: Random): Seq[Int] =
    Seq.fill(model.k)(rnd.nextInt(model.gf.size))

  "ReedSolomonModel" should "report the code parameters" in {
    val rs = new ReedSolomonModel(4, 2)
    assert(rs.n == 15)
    assert(rs.k == 11)
    assert(rs.parity == 4)
    val big = new ReedSolomonModel(8, 8)
    assert(big.n == 255 && big.k == 239)
  }

  it should "have a monic generator polynomial of degree 2t" in {
    for ((m, t) <- Seq((3, 1), (3, 2), (4, 2), (4, 3), (5, 3), (8, 8))) {
      val rs = new ReedSolomonModel(m, t)
      assert(rs.generator.length == 2 * t + 1)
      assert(rs.generator.last == 1)
    }
  }

  it should "have the generator vanish at the 2t consecutive roots, and only there" in {
    for (b <- Seq(0, 1, 2)) {
      val rs = new ReedSolomonModel(4, 3, b)
      for (i <- 0 until rs.parity) assert(rs.gf.polyEval(rs.generator, rs.gf.alphaPow(b + i)) == 0)
      assert(rs.gf.polyEval(rs.generator, rs.gf.alphaPow(b + rs.parity)) != 0)
    }
  }

  it should "encode the all-zero data to the all-zero code word" in {
    val rs = new ReedSolomonModel(4, 2)
    assert(rs.encode(Seq.fill(rs.k)(0)) == Seq.fill(rs.n)(0))
  }

  it should "produce systematic code words: the data symbols are unchanged" in {
    val rnd = new Random(1)
    val rs = new ReedSolomonModel(4, 2)
    for (_ <- 0 until 200) {
      val data = randomData(rs, rnd)
      val cw = rs.encode(data)
      assert(cw.length == rs.n)
      assert(cw.drop(rs.parity) == data)
    }
  }

  it should "produce code words with all syndromes zero" in {
    val rnd = new Random(2)
    for ((m, t, b) <- Seq((3, 1, 1), (3, 2, 1), (4, 2, 1), (4, 2, 0), (4, 3, 1), (5, 3, 1), (6, 4, 1), (8, 8, 1))) {
      val rs = new ReedSolomonModel(m, t, b)
      for (_ <- 0 until 100) {
        val cw = rs.encode(randomData(rs, rnd))
        assert(rs.syndromes(cw).forall(_ == 0), s"RS($m,$t,$b)")
      }
    }
  }

  it should "be linear: the sum of two code words is a code word" in {
    val rnd = new Random(3)
    val rs = new ReedSolomonModel(4, 2)
    for (_ <- 0 until 200) {
      val a = rs.encode(randomData(rs, rnd))
      val b = rs.encode(randomData(rs, rnd))
      assert(rs.isCodeword(a.zip(b).map { case (x, y) => x ^ y }))
    }
  }

  it should "give non-zero syndromes for a single wrong symbol" in {
    val rnd = new Random(4)
    val rs = new ReedSolomonModel(4, 2)
    val cw = rs.encode(randomData(rs, rnd))
    for (pos <- 0 until rs.n; err <- 1 until rs.gf.size) {
      val bad = cw.updated(pos, cw(pos) ^ err)
      assert(rs.syndromes(bad).exists(_ != 0), s"pos=$pos err=$err")
    }
  }

  it should "have a minimum distance of 2t + 1, checked on a small code" in {
    // RS(7,3) with t = 2 has minimum distance 5: no non-zero code word has weight below 5
    val rs = new ReedSolomonModel(3, 2)
    for (a <- 0 until 8; b <- 0 until 8; c <- 0 until 8 if a + b + c != 0) {
      val weight = rs.encode(Seq(a, b, c)).count(_ != 0)
      assert(weight >= 5, s"data=$a,$b,$c weight=$weight")
    }
  }

  it should "reject wrong lengths and symbols that are too large" in {
    val rs = new ReedSolomonModel(4, 2)
    assertThrows[IllegalArgumentException](rs.encode(Seq.fill(rs.k - 1)(0)))
    assertThrows[IllegalArgumentException](rs.encode(Seq.fill(rs.k)(16)))
    assertThrows[IllegalArgumentException](rs.syndromes(Seq.fill(rs.n - 1)(0)))
    assertThrows[IllegalArgumentException](new ReedSolomonModel(3, 4)) // leaves no data symbols
  }
}

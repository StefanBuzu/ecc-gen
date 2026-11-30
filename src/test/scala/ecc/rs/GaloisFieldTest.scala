package ecc.rs

import org.scalatest.flatspec.AnyFlatSpec

class GaloisFieldTest extends AnyFlatSpec {

  private val sizes = 2 to 8

  "GaloisField" should "have alpha as a primitive element, so that its powers are all non-zero elements" in {
    for (m <- sizes) {
      val gf = new GaloisField(m)
      val powers = (0 until gf.order).map(gf.alphaPow)
      assert(powers.toSet == (1 until gf.size).toSet, s"m=$m")
    }
  }

  it should "have consistent exp and log tables" in {
    for (m <- sizes) {
      val gf = new GaloisField(m)
      for (x <- 1 until gf.size) assert(gf.exp(gf.log(x)) == x, s"m=$m x=$x")
    }
  }

  it should "multiply with 0 and 1 as expected" in {
    val gf = new GaloisField(4)
    for (a <- 0 until gf.size) {
      assert(gf.mul(a, 0) == 0)
      assert(gf.mul(0, a) == 0)
      assert(gf.mul(a, 1) == a)
    }
  }

  it should "satisfy the field axioms, checked for every element of GF(2^4)" in {
    val gf = new GaloisField(4)
    val all = 0 until gf.size
    for (a <- all; b <- all) {
      assert(gf.mul(a, b) == gf.mul(b, a))
      for (c <- all) {
        assert(gf.mul(gf.mul(a, b), c) == gf.mul(a, gf.mul(b, c)))
        assert(gf.mul(a, gf.add(b, c)) == gf.add(gf.mul(a, b), gf.mul(a, c)))
      }
    }
  }

  it should "give every non-zero element an inverse" in {
    for (m <- sizes) {
      val gf = new GaloisField(m)
      for (a <- 1 until gf.size) assert(gf.mul(a, gf.inv(a)) == 1, s"m=$m a=$a")
    }
  }

  it should "divide as the inverse of multiplication" in {
    val gf = new GaloisField(5)
    for (a <- 0 until gf.size; b <- 1 until gf.size) assert(gf.mul(gf.div(a, b), b) == a)
  }

  it should "reject division by zero" in {
    assertThrows[IllegalArgumentException](new GaloisField(4).div(3, 0))
  }

  it should "reduce alpha^m with the primitive polynomial" in {
    // alpha^m = polynomial without its x^m term
    for (m <- sizes) {
      val gf = new GaloisField(m)
      assert(gf.alphaPow(m) == (gf.polynomial ^ gf.size), s"m=$m")
    }
  }

  it should "handle negative and large exponents of alpha" in {
    val gf = new GaloisField(4)
    assert(gf.alphaPow(-1) == gf.inv(gf.alphaPow(1)))
    assert(gf.alphaPow(gf.order) == 1)
    assert(gf.alphaPow(-gf.order) == 1)
    assert(gf.alphaPow(3 * gf.order + 2) == gf.alphaPow(2))
  }

  it should "compute powers consistently with repeated multiplication" in {
    val gf = new GaloisField(4)
    for (a <- 0 until gf.size; e <- 0 to 20) {
      val expected = (0 until e).foldLeft(1)((acc, _) => gf.mul(acc, a))
      assert(gf.pow(a, e) == expected, s"a=$a e=$e")
    }
  }

  it should "evaluate polynomials with Horner's rule" in {
    val gf = new GaloisField(4)
    // p(x) = 3 + 5x + 7x^2 evaluated at x = 6
    val x = 6
    val expected = gf.add(3, gf.add(gf.mul(5, x), gf.mul(7, gf.mul(x, x))))
    assert(gf.polyEval(Seq(3, 5, 7), x) == expected)
    assert(gf.polyEval(Seq(), x) == 0)
    assert(gf.polyEval(Seq(9), x) == 9)
  }

  it should "reject unsupported field sizes" in {
    assertThrows[IllegalArgumentException](new GaloisField(1))
    assertThrows[IllegalArgumentException](new GaloisField(9))
  }
}

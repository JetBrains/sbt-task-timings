import org.scalatest.funsuite.AnyFunSuite

class TempScalaTest extends AnyFunSuite:
  test("foo returns bar"):
    assert(Temp.foo() == "bar")

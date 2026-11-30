package ecc.rs

import chisel3._
import chisel3.util._
import ecc.{UartRx, UartTx}

/** A Reed-Solomon encoder and decoder behind a UART: a computer sends bytes over a serial line, the hardware answers.
  *
  * Every byte carries one symbol (the low m bits). The commands, each answered at once:
  *
  *  - `'E'` (0x45) and k symbols: the k data symbols are encoded. The answer is the n symbols of the code word, the 2t parity
  *    symbols first, then the data (see [[RsCode]]).
  *  - `'D'` (0x44) and n symbols: a received word is decoded. The answer is one status byte, then the k data symbols. The status
  *    byte has the number of corrected symbols in its low 7 bits and bit 7 set if the word is uncorrectable (then the data is
  *    returned as received).
  *  - `'I'` (0x49): the answer is 4 bytes with m, t, n and k, so that a program can find out which code it is talking to.
  *  - anything else: the answer is `'?'` (0x3F).
  *
  * Shortened words, text and files are the job of the program on the computer, the hardware always gets whole words.
  * One command at a time: the next one is read while the answer is being sent.
  *
  * @param code         the Reed-Solomon code
  * @param clocksPerBit clock cycles per serial bit, the clock frequency divided by the baud rate: 100 MHz and 115200 baud are 868
  */
class RsUartCodec(val code: RsCode, val clocksPerBit: Int) extends Module {
  import code._
  require(t <= 127, "the number of corrected symbols must fit into 7 bits")
  override def desiredName = s"RsUartCodec_${n}_$k"

  val io = IO(new Bundle {
    val rx = Input(Bool())
    val tx = Output(Bool())
  })

  private val uartRx = Module(new UartRx(clocksPerBit))
  private val uartTx = Module(new UartTx(clocksPerBit))
  private val enc = Module(new RsEncoder(code))
  private val dec = Module(new RsDecoder(code))
  uartRx.io.rx := io.rx
  io.tx := uartTx.io.tx

  private object S extends ChiselEnum { val idle, receive, runEnc, runDec, send = Value }
  private val state = RegInit(S.idle)
  private val isDecode = RegInit(false.B)
  private val word = Reg(Vec(n, UInt(m.W))) // the symbols that came in
  private val received = RegInit(0.U(log2Ceil(n + 1).W))
  private val expected = RegInit(0.U(log2Ceil(n + 1).W))
  private val fed = RegInit(false.B) // the word has gone into the encoder or the decoder
  private val reply = Reg(Vec(n + 1, UInt(8.W)))
  private val replyLen = RegInit(0.U(log2Ceil(n + 2).W))
  private val sent = RegInit(0.U(log2Ceil(n + 2).W))

  private def startReply(len: Int): Unit = { replyLen := len.U; sent := 0.U; state := S.send }

  enc.io.in.valid := false.B
  enc.io.in.bits := VecInit(word.take(k))
  enc.io.out.ready := false.B
  dec.io.in.valid := false.B
  dec.io.in.bits := word
  dec.io.out.ready := false.B
  uartTx.io.in.valid := false.B
  uartTx.io.in.bits := reply(sent(log2Ceil(n + 1) - 1, 0)) // sent can be one more than the last index, then nothing is sent

  switch(state) {
    is(S.idle) {
      when(uartRx.io.out.valid) {
        switch(uartRx.io.out.bits) {
          is(0x45.U) { isDecode := false.B; expected := k.U; received := 0.U; state := S.receive }
          is(0x44.U) { isDecode := true.B; expected := n.U; received := 0.U; state := S.receive }
          is(0x49.U) {
            reply(0) := m.U; reply(1) := t.U; reply(2) := n.U; reply(3) := k.U
            startReply(4)
          }
        }
        when(!(uartRx.io.out.bits === 0x45.U || uartRx.io.out.bits === 0x44.U || uartRx.io.out.bits === 0x49.U)) {
          reply(0) := 0x3F.U
          startReply(1)
        }
      }
    }
    is(S.receive) {
      when(uartRx.io.out.valid) {
        word(received) := uartRx.io.out.bits(m - 1, 0)
        received := received + 1.U
        when(received + 1.U === expected) { fed := false.B; state := Mux(isDecode, S.runDec, S.runEnc) }
      }
    }
    is(S.runEnc) {
      enc.io.in.valid := !fed
      when(enc.io.in.fire) { fed := true.B }
      enc.io.out.ready := true.B
      when(enc.io.out.fire) {
        for (i <- 0 until n) reply(i) := enc.io.out.bits(i)
        startReply(n)
      }
    }
    is(S.runDec) {
      dec.io.in.valid := !fed
      when(dec.io.in.fire) { fed := true.B }
      dec.io.out.ready := true.B
      when(dec.io.out.fire) {
        reply(0) := Cat(dec.io.out.bits.uncorrectable, dec.io.out.bits.errors.pad(7))
        for (i <- 0 until k) reply(1 + i) := dec.io.out.bits.data(i)
        startReply(k + 1)
      }
    }
    is(S.send) {
      uartTx.io.in.valid := sent =/= replyLen
      when(uartTx.io.in.fire) { sent := sent + 1.U }
      when(sent === replyLen) { state := S.idle }
    }
  }
}

/** Generate Verilog for the UART codec, e.g. `sbt "runMain ecc.rs.RsUartCodecGen 4 2 868"` for RS(15,11) at 115200 baud and a
  * 100 MHz clock. The arguments are m, t and the clock cycles per bit. The file is written to `generated/rs`.
  */
object RsUartCodecGen extends App {
  val m = if (args.length > 0) args(0).toInt else 4
  val t = if (args.length > 1) args(1).toInt else 2
  val clocksPerBit = if (args.length > 2) args(2).toInt else 868
  val code = RsCode(m, t)
  println(s"$code, $clocksPerBit clock cycles per bit")
  _root_.circt.stage.ChiselStage.emitSystemVerilogFile(new RsUartCodec(code, clocksPerBit), Array("--target-dir", "generated/rs"), RsVerilog.yosysFriendly)
}

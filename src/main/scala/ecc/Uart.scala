package ecc

import chisel3._
import chisel3.util._

/** UART transmitter, 8N1: one start bit (0), 8 data bits with the lowest bit first, one stop bit (1), no parity.
  * The line is 1 when idle. A byte takes 10 bit times of `clocksPerBit` clock cycles, and the next byte can follow at once.
  *
  * @param clocksPerBit clock cycles per bit: the clock frequency divided by the baud rate, e.g. 100 MHz / 115200 = 868
  */
class UartTx(val clocksPerBit: Int) extends Module {
  require(clocksPerBit >= 2, "a bit takes at least 2 clock cycles")
  val io = IO(new Bundle {
    val in = Flipped(Decoupled(UInt(8.W)))
    val tx = Output(Bool())
  })

  private val busy = RegInit(false.B)
  private val shift = RegInit("h3ff".U(10.W)) // the bits still to send, the one that is on the line first: stop, data 7..0, start
  private val bits = RegInit(0.U(4.W)) // bits sent so far
  private val clocks = RegInit(0.U(log2Ceil(clocksPerBit).max(1).W)) // clock cycles of the bit that is on the line

  io.in.ready := !busy
  io.tx := Mux(busy, shift(0), true.B)

  when(io.in.fire) {
    shift := Cat(1.U(1.W), io.in.bits, 0.U(1.W))
    busy := true.B
    bits := 0.U
    clocks := 0.U
  }.elsewhen(busy) {
    when(clocks === (clocksPerBit - 1).U) {
      clocks := 0.U
      shift := Cat(1.U(1.W), shift(9, 1))
      bits := bits + 1.U
      when(bits === 9.U) { busy := false.B }
    }.otherwise {
      clocks := clocks + 1.U
    }
  }
}

/** UART receiver for the same format. It waits for the start bit, looks at every bit in the middle of its time, and gives a byte
  * (`out.valid` for one cycle) if the stop bit is 1. A byte with a wrong stop bit is dropped.
  *
  * @param clocksPerBit clock cycles per bit, at least 4 (the middle of a bit has to be found)
  */
class UartRx(val clocksPerBit: Int) extends Module {
  require(clocksPerBit >= 4, "a bit takes at least 4 clock cycles for the receiver")
  val io = IO(new Bundle {
    val rx = Input(Bool())
    val out = Valid(UInt(8.W))
  })

  // the line comes from outside the clock domain: two flip-flops make it safe to use
  private val line = RegNext(RegNext(io.rx, true.B), true.B)

  private object S extends ChiselEnum { val idle, start, data, stop = Value }
  private val state = RegInit(S.idle)
  private val clocks = RegInit(0.U(log2Ceil(clocksPerBit).max(1).W))
  private val bits = RegInit(0.U(3.W))
  private val shift = RegInit(0.U(8.W))

  io.out.valid := false.B
  io.out.bits := shift

  switch(state) {
    is(S.idle) {
      when(!line) { state := S.start; clocks := 0.U }
    }
    is(S.start) { // half a bit later we are in the middle of the start bit, it must still be 0
      when(clocks === (clocksPerBit / 2 - 1).U) {
        clocks := 0.U
        when(!line) { state := S.data; bits := 0.U }.otherwise { state := S.idle }
      }.otherwise { clocks := clocks + 1.U }
    }
    is(S.data) { // then in the middle of every bit
      when(clocks === (clocksPerBit - 1).U) {
        clocks := 0.U
        shift := Cat(line, shift(7, 1))
        when(bits === 7.U) { state := S.stop }.otherwise { bits := bits + 1.U }
      }.otherwise { clocks := clocks + 1.U }
    }
    is(S.stop) {
      when(clocks === (clocksPerBit - 1).U) {
        clocks := 0.U
        state := S.idle
        io.out.valid := line // a wrong stop bit means the byte is dropped
      }.otherwise { clocks := clocks + 1.U }
    }
  }
}

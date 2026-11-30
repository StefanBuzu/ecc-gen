# Verilator for the Reed-Solomon tests and demos

The default simulator of ChiselTest (Treadle) is too slow for RS(255,239). Verilator compiles the generated Verilog to C++ and is fast enough.

- **Version:** ChiselTest needs Verilator **5.48 or older**, 5.50 and newer do not work. We used 5.048, built from source.
- **Windows:** it was run in WSL (Ubuntu 24.04). The demos start it from there: `demos\3_terminal_rs255_wsl.bat`, and `scripts/rs_terminal.sh --verilator` inside WSL.
- **Skipped when missing:** the Verilator tests (`RsVerilatorTest`, the RS(31,25) tests of the serial link) are skipped when Verilator is not installed.
- **The precompiled-header error.** For the big design the build of the generated C++ failed with
  `fatal error: V..._pch.h.fast: No such file`, GCC did not accept the precompiled header. We worked around it in the installed
  `verilated.mk` (`/usr/local/share/verilator/include/verilated.mk`) by setting `VK_PCH_I_FAST` and `VK_PCH_I_SLOW` to empty
  (lines 197 and 198 of our copy). This is a change of the installed Verilator, not of this repository.

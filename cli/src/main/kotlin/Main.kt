package ch.nokillswit.anubis.cli

import kotlin.system.exitProcess

/** The process entry point: everything testable lives in [run]; this line only hands its code to the OS. */
fun main(args: Array<String>) {
    exitProcess(run(args.toList(), System.out, System.err))
}

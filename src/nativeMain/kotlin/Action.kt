sealed class Action {
    data object Start : Action()
    data object Stop : Action()
    data object Restart : Action()
    data object Log : Action()
    data object Status : Action()
    data object Commit : Action()
    data object Delete : Action()
    data object InternalDaemon : Action()
    data class Unknown(val command: String) : Action()

    companion object {
        fun fromString(arg: String?): Action {
            if (arg == null) return Commit
            return when (arg.lowercase()) {
                "start" -> Start
                "stop" -> Stop
                "restart" -> Restart
                "log" -> Log
                "status" -> Status
                "delete" -> Delete
                "internal-daemon" -> InternalDaemon
                else -> Unknown(arg)
            }
        }
    }
}

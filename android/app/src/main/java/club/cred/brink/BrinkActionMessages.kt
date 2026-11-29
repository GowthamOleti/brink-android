package club.cred.brink

/** "1 episode", "3 episodes": English copy written in code, which said "1 episodes". */
internal fun brinkCount(count: Int, one: String, many: String = one + "s"): String = "$count ${if (count == 1) one else many}"

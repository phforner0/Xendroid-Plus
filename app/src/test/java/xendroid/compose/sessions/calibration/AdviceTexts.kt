package xendroid.compose.sessions.calibration

/** The strings the rules may name and how many arguments each is given: what strings_advice.xml has to hold. */
object AdviceTexts {
    val TITLES = setOf("adv_t_system_driver", "adv_t_reset_game", "adv_t_reset_profile", "adv_t_not_opened", "adv_t_pipelines", "adv_t_scale",
        "adv_t_steady", "adv_t_audio", "adv_t_audio_slow", "adv_t_heat", "adv_t_hot", "adv_t_memory", "adv_t_killed", "adv_t_crash")
    val EVIDENCE = mapOf(
        "adv_r_driver_crash" to 1, "adv_r_driver_crash_unnamed" to 0, "adv_r_driver_lost" to 1, "adv_r_driver_lost_unnamed" to 0, "adv_r_crash_unknown" to 0, "adv_r_crash_elsewhere" to 0,
        "adv_r_reset_game" to 1, "adv_r_reset_profile" to 0, "adv_r_guard" to 0, "adv_r_guard_clears" to 0,
        "adv_r_memory" to 0, "adv_r_memory_scale" to 1, "adv_r_memory_apps" to 0, "adv_r_killed" to 0,
        "adv_r_crash_app" to 0, "adv_r_crash_game" to 0, "adv_r_crash_frozen" to 0,
        "adv_r_scale" to 3, "adv_r_scale_ran" to 2, "adv_r_scale_pixels" to 1, "adv_r_steady" to 2,
        "adv_r_pipelines" to 2, "adv_r_pipelines_next" to 0, "adv_r_pipelines_sync" to 0, "adv_r_pipelines_threads" to 2,
        "adv_r_audio" to 1, "adv_r_audio_slow" to 0, "adv_r_heat_limit" to 2, "adv_r_heat" to 3)
    val AGAINST = mapOf("adv_r_driver_slower" to 0, "adv_a_driver_clean" to 1, "adv_a_cpu" to 0, "adv_a_slow_motion" to 0, "adv_a_pop_in" to 0,
        "adv_a_bluetooth" to 0, "adv_a_scene" to 0, "adv_a_charging" to 0)
}

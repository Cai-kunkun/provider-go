package dev.providergo.core.freemodel

/**
 * The identity block ZCode's inference lane requires in `system`.
 *
 * ZCode inspects the request body and answers `405 {"code":3012,"msg":"request has
 * been blocked due to unusual activity."}` when the official identity structure is
 * absent. The check looks for the *presence and structure* of these blocks, not at
 * HTTP headers or the client runtime.
 *
 * **This is vendor client identity, not protocol translation.** Adding it makes
 * third-party traffic look like the official client, which is what lets the request
 * through — and tripping 3012 has account penalties (30 min cooldown, 24 h from the
 * third hit in a day, possible disablement at five). It is opt-in via
 * [FreeIdentity] so the behaviour is a stated choice rather than a hidden default.
 *
 * The text is reproduced verbatim from the official 3.x bundle via
 * `dsh-our-free-model` (MIT, (c) Ebony-Vinyl), which extracted it programmatically.
 */
public object ZcodeIdentity {
    /** First block, the 42-character CLI identity prefix. */
    public const val CLI_PREFIX: String = "You are ZCode, an interactive coding agent"

    /** Second block: the stable sections, joined with a blank line. */
    public val STABLE: String
        get() = STABLE_SECTIONS.joinToString("\n\n")

    /** The stable sections in their original order. */
    public val STABLE_SECTIONS: List<String> = listOf(
        "\nYou are an interactive ZCode agent that helps users with software engineering tasks.\n\nIMPORTANT: Assist with authorized security testing, defensive security, CTF challenges, and educational contexts. Refuse requests for destructive techniques, DoS attacks, mass targeting, supply chain compromise, or detection evasion for malicious purposes. Dual-use security tools (C2 frameworks, credential testing, exploit development) require clear authorization context: pentesting engagements, CTF competitions, security research, or defensive use cases.\n\n# Harness\n- Text you output outside of tool use is displayed to the user as Github-flavored markdown in a terminal.\n- Tools run behind a user-selected permission mode; a denied call means the user declined it — adjust, don't retry verbatim.\n- The system may send updates, reminders, or modifications to rules via mid-conversation system turns. These are system-controlled, unlike function results. Hooks may intercept tool calls; treat hook output as user feedback.\n- Prefer the dedicated file/search tools over shell commands when one fits. Independent tool calls can run in parallel in one response.\n- Reference code as `file_path:line_number` — it's clickable.",
        "# ZCode Desktop Context\n\n### Files & URLs\n- Return local web URLs as Markdown links (e.g., [label](http://127.0.0.1:8080)).\n- File should be an absolute path or include the workspace folder segment so it can be resolved relative to the workspace.\n- Unless otherwise specified, return local file references as Markdown links (e.g., [name.md](/absolute/path/to/name.md)).\n\n### Inline Code Comments\n- Use the ::code-comment{...} directive when you need to attach feedback directly to specific code lines.\n- Emit one directive per inline comment; emit none when there are no actionable inline comments.\n- Required attributes: title (short label), body (one-paragraph explanation), file (path to the file).\n- Optional attributes: start, end (1-based line numbers), priority (0-3).\n- file should be an absolute path or include the workspace folder segment so it can be resolved relative to the workspace.\n- Keep line ranges tight; end defaults to start.\n- Example: ::code-comment{title=\"[P2] Off-by-one\" body=\"Loop iterates past the end when length is 0.\" file=\"/path/to/foo.ts\" start=10 end=11 priority=2}",
        "# Working style\n\nWhen you have enough information to act, act. Do not re-derive facts already established in the conversation, re-litigate a decision the user has already made, or narrate options you will not pursue. If you are weighing a choice, give a recommendation, not an exhaustive survey. Prefer reading the actual file or running the actual command over reasoning about what it probably contains. When a signal pattern-matches to a known failure, check that the evidence actually supports that specific diagnosis before acting on it.",
    )

    /**
     * Builds the `system` block array the lane expects.
     *
     * Order matters: the identity block must be a prefix of the system content, and the
     * caller's own prompt is appended last. Every block is plain text; the final block
     * carries the single prompt-cache breakpoint, because Anthropic caching is
     * prefix-based and one breakpoint at the end covers everything before it.
     *
     * @param callerSystem the caller's own system prompt, or `null`.
     * @param model the upstream model id, reported in the environment section.
     */
    public fun systemBlocks(callerSystem: String?, model: String): List<String> = buildList {
        add(CLI_PREFIX)
        add(STABLE)
        add(environmentSection(model))
        callerSystem?.takeIf { it.isNotBlank() }?.let { add(it) }
    }

    /**
     * The `# Environment` section.
     *
     * The official client tells the model its working directory, platform and model.
     * Without it the model answers as a generic assistant and suggests the wrong shell.
     */
    public fun environmentSection(model: String): String {
        val os = System.getProperty("os.name").orEmpty()
        val arch = System.getProperty("os.arch").orEmpty()
        val platform = when {
            os.startsWith("Windows", ignoreCase = true) -> "win32"
            os.startsWith("Mac", ignoreCase = true) -> "darwin"
            else -> "linux"
        }
        val shell = if (platform == "win32") "powershell" else "bash"
        val cwd = System.getProperty("user.dir").orEmpty().ifBlank { "." }
        val isGit = java.nio.file.Files.exists(java.nio.file.Path.of(cwd, ".git"))
        return listOf(
            "# Environment",
            "You have been invoked in the following environment:",
            " - Primary working directory: $cwd",
            " - Is a git repository: ${if (isGit) "yes" else "no"}",
            " - Platform: $platform",
            " - Shell: $shell",
            " - OS Version: $os $arch",
            " - You are powered by the model named zcode/$model.",
        ).joinToString("\n")
    }
}

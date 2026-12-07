package me.rerere.rikkahub.ui.components.ai

import java.util.Locale

internal val SHELL_COMMAND_SEPARATORS = setOf("&&", "||", ";", "|")

private val SHELL_ENV_ASSIGNMENT = Regex("^[A-Za-z_][A-Za-z0-9_]*=.*", RegexOption.DOT_MATCHES_ALL)

private const val MAX_SHELL_UNWRAP_DEPTH = 4

private val SHELL_WRAPPER_BINARIES = setOf("sh", "bash", "zsh", "dash", "ash", "ksh")

private val ENV_VALUE_TAKING_FLAGS = setOf("-u", "--unset", "-C", "--chdir", "-P")

private val TIME_VALUE_TAKING_FLAGS = setOf("-f", "--format", "-o", "--output")

private val TIMEOUT_VALUE_TAKING_FLAGS = setOf("-k", "--kill-after", "-s", "--signal")

private val SUDO_VALUE_TAKING_FLAGS = setOf(
    "-u",
    "--user",
    "-g",
    "--group",
    "-C",
    "--close-from",
    "-D",
    "--chdir",
    "-h",
    "--host",
    "-p",
    "--prompt",
    "-r",
    "--role",
    "-t",
    "--type",
    "-T",
    "--command-timeout",
    "-U",
    "--other-user",
)

internal val EXTERNAL_AGENT_EXECUTABLES = setOf(
    "agy",
    "agyt",
    "antigravity",
    "codex",
    "claude",
    "gemini",
    "hermes",
    "hermes-agent",
)

internal fun shellCommandBasename(executableToken: String?): String? = executableToken
    ?.trim()
    ?.substringAfterLast('/')
    ?.takeIf { it.isNotBlank() }

internal fun isExternalAgentCommand(command: String): Boolean {
    val tokens = unwrapExecutableTokens(tokenizeShellCommand(command))
    val basename = shellCommandBasename(tokens.firstOrNull())?.lowercase(Locale.ROOT) ?: return false
    return basename in EXTERNAL_AGENT_EXECUTABLES
}

internal fun tokenizeShellCommand(raw: String): List<String> {
    val result = mutableListOf<String>()
    val current = StringBuilder()
    var quote: Char? = null
    var i = 0

    fun flush() {
        if (current.isNotEmpty()) {
            result.add(current.toString())
            current.setLength(0)
        }
    }

    while (i < raw.length) {
        val ch = raw[i]
        when {
            quote != null -> {
                if (ch == quote) {
                    quote = null
                } else if (quote == '"' && ch == '\\' && i + 1 < raw.length) {
                    val next = raw[i + 1]
                    if (next == '"' || next == '\\') {
                        current.append(next)
                        i++
                    } else {
                        current.append(ch)
                    }
                } else {
                    current.append(ch)
                }
            }

            ch == '\'' || ch == '"' -> {
                quote = ch
            }

            ch == '\\' && i + 1 < raw.length -> {
                val next = raw[i + 1]
                if (next == '\n') {
                    i++
                } else if (next == '\r' && i + 2 < raw.length && raw[i + 2] == '\n') {
                    i += 2
                } else {
                    current.append(next)
                    i++
                }
            }

            ch == '\n' -> {
                flush()
                if (result.isNotEmpty() && result.last() !in SHELL_COMMAND_SEPARATORS) {
                    result.add(";")
                }
            }

            ch.isWhitespace() -> {
                flush()
            }

            ch == '&' && i + 1 < raw.length && raw[i + 1] == '&' -> {
                flush()
                result.add("&&")
                i++
            }

            ch == '|' && i + 1 < raw.length && raw[i + 1] == '|' -> {
                flush()
                result.add("||")
                i++
            }

            ch == ';' || ch == '|' -> {
                flush()
                result.add(ch.toString())
            }

            else -> {
                current.append(ch)
            }
        }
        i++
    }
    flush()
    return result
}

internal fun unwrapExecutableTokens(
    tokens: List<String>,
    depth: Int = 0,
): List<String> {
    var index = 0
    while (index < tokens.size) {
        val token = tokens[index]
        if (token in SHELL_COMMAND_SEPARATORS) break
        val base = shellCommandBasename(token)?.lowercase(Locale.ROOT)
        when {
            SHELL_ENV_ASSIGNMENT.matches(token) -> {
                index++
            }

            token == "cd" -> {
                val sepIdx = (index + 1 until tokens.size).firstOrNull {
                    tokens[it] in SHELL_COMMAND_SEPARATORS
                }
                if (sepIdx != null && (tokens[sepIdx] == "&&" || tokens[sepIdx] == ";")) {
                    index = sepIdx + 1
                } else {
                    break
                }
            }

            token == "exec" -> {
                index++
                while (index < tokens.size) {
                    val next = tokens[index]
                    when {
                        next == "--" -> {
                            index++
                            break
                        }

                        next == "-a" -> {
                            index += if (index + 1 < tokens.size && tokens[index + 1] !in SHELL_COMMAND_SEPARATORS) {
                                2
                            } else {
                                1
                            }
                        }

                        next == "-c" || next == "-l" -> {
                            index++
                        }

                        else -> {
                            break
                        }
                    }
                }
            }

            base == "env" -> {
                index++
                while (index < tokens.size) {
                    val next = tokens[index]
                    if (next in SHELL_COMMAND_SEPARATORS) break
                    when {
                        next == "--" -> {
                            index++
                            break
                        }

                        next in ENV_VALUE_TAKING_FLAGS -> {
                            index += if (index + 1 < tokens.size && tokens[index + 1] !in SHELL_COMMAND_SEPARATORS) {
                                2
                            } else {
                                1
                            }
                        }

                        next.startsWith("-") || SHELL_ENV_ASSIGNMENT.matches(next) -> {
                            index++
                        }

                        else -> {
                            break
                        }
                    }
                }
            }

            base == "nohup" -> {
                index++
                if (index < tokens.size && tokens[index] == "--") {
                    index++
                }
            }

            base == "time" -> {
                index++
                while (index < tokens.size) {
                    val next = tokens[index]
                    if (next in SHELL_COMMAND_SEPARATORS) break
                    when {
                        next == "--" -> {
                            index++
                            break
                        }

                        next in TIME_VALUE_TAKING_FLAGS -> {
                            index += if (index + 1 < tokens.size && tokens[index + 1] !in SHELL_COMMAND_SEPARATORS) {
                                2
                            } else {
                                1
                            }
                        }

                        next.startsWith("-") -> {
                            index++
                        }

                        else -> {
                            break
                        }
                    }
                }
            }

            base == "timeout" -> {
                index++
                while (index < tokens.size) {
                    val next = tokens[index]
                    if (next in SHELL_COMMAND_SEPARATORS) break
                    when {
                        next == "--" -> {
                            index++
                            break
                        }

                        next in TIMEOUT_VALUE_TAKING_FLAGS -> {
                            index += if (index + 1 < tokens.size && tokens[index + 1] !in SHELL_COMMAND_SEPARATORS) {
                                2
                            } else {
                                1
                            }
                        }

                        next.startsWith("-") -> {
                            index++
                        }

                        else -> {
                            break
                        }
                    }
                }
                if (index < tokens.size && tokens[index] !in SHELL_COMMAND_SEPARATORS) {
                    index++
                }
            }

            base == "sudo" -> {
                index++
                while (index < tokens.size) {
                    val next = tokens[index]
                    if (next in SHELL_COMMAND_SEPARATORS) break
                    when {
                        next == "--" -> {
                            index++
                            break
                        }

                        next in SUDO_VALUE_TAKING_FLAGS -> {
                            index += if (index + 1 < tokens.size && tokens[index + 1] !in SHELL_COMMAND_SEPARATORS) {
                                2
                            } else {
                                1
                            }
                        }

                        next.startsWith("-") || SHELL_ENV_ASSIGNMENT.matches(next) -> {
                            index++
                        }

                        else -> {
                            break
                        }
                    }
                }
            }

            base != null && base in SHELL_WRAPPER_BINARIES && depth < MAX_SHELL_UNWRAP_DEPTH -> {
                val innerCommand = extractShellWrapperCommand(tokens, index + 1)
                if (innerCommand != null) {
                    return unwrapExecutableTokens(tokenizeShellCommand(innerCommand), depth + 1)
                }
                break
            }

            else -> {
                break
            }
        }
    }
    val remaining = tokens.subList(index, tokens.size)
    val stopAt = remaining.indexOfFirst { it in SHELL_COMMAND_SEPARATORS }
    return if (stopAt >= 0) remaining.subList(0, stopAt) else remaining
}

private fun extractShellWrapperCommand(tokens: List<String>, startIndex: Int): String? {
    var i = startIndex
    var hasCommandFlag = false
    while (i < tokens.size) {
        val opt = tokens[i]
        if (opt in SHELL_COMMAND_SEPARATORS) return null
        when {
            opt == "--" -> {
                i++
                break
            }

            opt == "-o" || opt == "+o" -> {
                i += 2
            }

            opt.startsWith("--") -> {
                i++
            }

            opt.startsWith("-") && opt.length > 1 -> {
                val flags = opt.substring(1)
                if ('c' in flags) hasCommandFlag = true
                i += if ('o' in flags) 2 else 1
            }

            opt.startsWith("+") && opt.length > 1 -> {
                val flags = opt.substring(1)
                i += if ('o' in flags) 2 else 1
            }

            else -> {
                break
            }
        }
    }
    if (!hasCommandFlag || i >= tokens.size) return null
    val command = tokens[i]
    return command.takeIf { it !in SHELL_COMMAND_SEPARATORS }
}

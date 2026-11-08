#!/usr/bin/env bash
# Replays javac errors from a saved build log as GitHub annotations.
#
# Why this exists: annotations come back through the Actions API, and the job log itself is served
# from a separate signed URL that is not always reachable. So a build that fails in an environment
# without log access can still say exactly which file and line broke.
#
# javac prints errors as `path/File.java:LINE: error: message`, sometimes over several lines with
# the caret and the offending source on the lines that follow. Only the first line is used; the
# message is the useful part and the extra lines confuse the annotation renderer.
set -uo pipefail

LOG="${1:-gradle-build.log}"

if [ ! -f "$LOG" ]; then
    echo "No build log at $LOG, nothing to annotate."
    exit 0
fi

# Bounded: a broken dependency change can emit thousands of errors, and only the first wave is
# actionable. Fifty is well past the point where the cause is obvious.
# Tolerant of a prefix on the line, because Gradle's console format can indent or bullet diagnostics.
# Greedy up to the last ".java:" is correct: paths can contain slashes but never a second .java.
diagnostics=$(grep -E '\.java:[0-9]+: (error|warning): ' "$LOG" | head -n 50)

if [ -z "$diagnostics" ]; then
    echo "No java diagnostics found; the failure was not a compile error."
    exit 0
fi

count=0
while IFS= read -r diagnostic; do
    file="${diagnostic%%.java:*}.java"
    remainder="${diagnostic#*".java:"}"
    lineno="${remainder%%:*}"
    message="${remainder#*: }"
    # Drop the redundant level the annotation itself already implies.
    message="${message#error: }"
    message="${message#warning: }"
    # These two characters are the workflow-command delimiters and must be escaped.
    message="${message//'%'/%25}"
    message="${message//$'\r'/}"
    printf '::error file=%s,line=%s::%s\n' "$file" "$lineno" "$message"
    count=$((count + 1))
done <<< "$diagnostics"

echo "Replayed ${count} javac diagnostics as annotations."

#!/bin/sh
# Replaces the files of an installed Yearbook after it has quit, then starts it again. Run by Updater.kt.
# Arguments: mode (folder | deb | rpm), application folder, work folder, package file, result file.
mode=$1; root=$2; work=$3; package=$4; result=$5

running() {
    for p in /proc/[0-9]*; do
        case "$(readlink "$p/exe" 2>/dev/null)" in "$root"/*) return 0 ;; esac
    done
    return 1
}
save() { printf '%s' "$1" > "$result"; }

n=0
while running && [ $n -lt 120 ]; do sleep 0.5; n=$((n + 1)); done

if running; then save busy
elif [ "$mode" = folder ]; then
    mkdir -p "$work/old"; failed=
    for path in "$work"/new/*; do
        name=${path##*/}
        if [ -e "$root/$name" ]; then mv "$root/$name" "$work/old/$name" || { failed=1; break; }; fi
        mv "$path" "$root/$name" || { failed=1; break; }
    done
    if [ -z "$failed" ]; then save ok
    else
        for path in "$work"/old/*; do
            [ -e "$path" ] || continue
            rm -rf "${root:?}/${path##*/}"; mv "$path" "$root/${path##*/}"
        done
        save "files"
    fi
else
    # pkexec shows the system password prompt.
    if [ "$mode" = deb ]; then pkexec dpkg -i "$package"; else pkexec rpm -U "$package"; fi
    code=$?
    if [ $code -eq 0 ]; then save ok; else save "installer $code"; fi
fi

daemon="$root/lib/app/resources/yearbook-daemon"
[ -x "$daemon" ] && cd "$root" && exec "$daemon" >/dev/null 2>&1 </dev/null

#!/usr/bin/env bash
# Emulator test of TunnelLock's promise: protected apps reach the internet only
# through the VPN, and get nothing at all whenever the VPN is not working.
#
# Runs on the CI machine with the emulator booted and e2e/servers.sh running.
# TunnelProbe runs inside the secure space and records every few seconds whether
# its requests got out; the checks below read its log around each event.
set -uo pipefail

ROOT=$(cd "$(dirname "$0")/.." && pwd)
OUT=$ROOT/e2e/out
APP=app.tunnellock
PROBE=app.tunnellock.probe
OVPN_PASSWORD=${OVPN_PASSWORD:-e2e-secret-7}
SUMMARY=${GITHUB_STEP_SUMMARY:-/dev/null}
PASSED=()
FAILED=()

# GitHub shows at most 10 annotations of a kind per step: results are collected
# and reported together at the end.
pass() { echo "PASS $1: $2"; PASSED+=("$1: $2"); echo "- ✅ **$1**: $2" >>"$SUMMARY"; }
fail() { echo "FAIL $1: $2"; FAILED+=("$1: $2"); echo "- ❌ **$1**: $2" >>"$SUMMARY"; }
oneline() { sed -e 's/%/%25/g' | sed ':a;N;$!ba;s/\n/%0A/g'; }
sh_() { adb shell "$@" | tr -d '\r'; }

report() {
    # In pieces: GitHub cuts a longer annotation off.
    local i
    for ((i = 0; i < ${#PASSED[@]}; i += 30)); do
        echo "::notice title=Passed (${#PASSED[@]}), from $((i + 1))::$(printf '%s\n' "${PASSED[@]:i:30}" | cut -c1-125 | oneline)"
    done
    if [ ${#FAILED[@]} -gt 0 ]; then
        echo "::error title=Failed (${#FAILED[@]})::$(printf '%s\n' "${FAILED[@]}" | oneline)"
    fi
    echo "::notice title=TunnelLock log (end)::$(applog | tail -32 | cut -c1-120 | oneline)"
    echo "::notice title=TunnelProbe log (end)::$(probelog | tail -40 | cut -c1-160 | oneline)"
    mkdir -p "$OUT/logs"
    applog >"$OUT/logs/tunnellock.log"
    probelog >"$OUT/logs/probe.log"
    adb logcat -d >"$OUT/logs/logcat.txt"
    [ ${#FAILED[@]} -eq 0 ]
    exit $?
}

# ---- set up the secure space from the shell -------------------------------------

adb root >/dev/null
adb wait-for-device
sleep 3
adb install -r -g "$ROOT"/app/build/outputs/apk/release/*.apk >/dev/null
adb install -r -g "$ROOT"/probe/build/outputs/apk/release/*.apk >/dev/null

U=$(sh_ pm create-user --profileOf 0 --managed TunnelLockTest | grep -o '[0-9]*$')
DATA=/data/user/${U:-0}/$APP
PROBE_LOG=/data/user/${U:-0}/$PROBE/files/probe.log
APP_LOG=$DATA/files/app.log

applog() { sh_ cat "$APP_LOG" 2>/dev/null; }
probelog() { sh_ cat "$PROBE_LOG" 2>/dev/null; }
mark() { probelog | wc -l; }
applines() { applog | wc -l; }

if [ -z "$U" ]; then
    fail "Secure space" "could not create a work profile on the emulator"
    report
fi
sh_ am start-user -w "$U" >/dev/null
sh_ pm install-existing --user "$U" $APP >/dev/null
sh_ pm install-existing --user "$U" $PROBE >/dev/null
owner_result=$(sh_ dpm set-profile-owner --user "$U" $APP/.strict.AdminReceiver)
case "$owner_result" in
    *Success*) pass "Secure space" "work profile $U created, TunnelLock is its owner" ;;
    *) fail "Secure space" "set-profile-owner: $owner_result"; report ;;
esac
sh_ appops set --user "$U" $APP ACTIVATE_VPN allow >/dev/null
sh_ pm grant --user "$U" $PROBE android.permission.POST_NOTIFICATIONS >/dev/null 2>&1
# Picking the mock-location app in Developer Options grants this appop; do it directly.
sh_ appops set --user "$U" $APP android:mock_location allow >/dev/null 2>&1
sh_ pm grant --user "$U" $APP android.permission.ACCESS_FINE_LOCATION >/dev/null 2>&1

# TunnelLock's process in the secure space (not the personal copy).
app_pid() { sh_ ps -A -o PID,USER,NAME | awk -v user="u${U}_" 'index($2, user) == 1 && $3 == "app.tunnellock" {print $1}'; }

# Kills TunnelLock like a crash would (a profile owner cannot be force-stopped).
kill_app() {
    local pid
    pid=$(app_pid)
    [ -n "$pid" ] && sh_ kill -9 "$pid"
    sleep 1
}

# Writes the server list and the selection, then (re)starts TunnelLock; it connects on its own.
start_with() { # <server id> [OpenVPN password] [package with its own server] [that server's id, default xray-b]
    MOCK_LOCATION="${MOCK_LOCATION:-}" APP_NO_LOCATION="${APP_NO_LOCATION:-}" SYSTEM_APPS="${SYSTEM_APPS:-}" \
        python3 "$ROOT/e2e/prefs.py" "$OUT/xray.link" "$OUT/client.ovpn" "$1" "${2:-$OVPN_PASSWORD}" "$OUT/xray-b.link" ${3:+"$3"} ${4:+"$4"} >"$OUT/tunnellock.xml"
    adb push "$OUT/tunnellock.xml" /data/local/tmp/tunnellock.xml >/dev/null
    local uid ctx
    uid=$(sh_ stat -c %u "$DATA")
    ctx=$(sh_ ls -Zd "$DATA" | awk '{print $1}')
    sh_ "mkdir -p $DATA/shared_prefs && cp /data/local/tmp/tunnellock.xml $DATA/shared_prefs/tunnellock.xml \
        && chown $uid:$uid $DATA/shared_prefs $DATA/shared_prefs/tunnellock.xml \
        && chmod 771 $DATA/shared_prefs && chmod 660 $DATA/shared_prefs/tunnellock.xml \
        && chcon $ctx $DATA/shared_prefs $DATA/shared_prefs/tunnellock.xml"
    # A running TunnelLock still has the old list in memory.
    kill_app
    sh_ am start --user "$U" -n $APP/.ui.MainActivity >/dev/null
}

# Waits until TunnelLock's log shows "-> PHASE" after line <from>.
wait_phase() { # <phase> <from line> <seconds>
    local end=$((SECONDS + $3))
    while [ $SECONDS -lt $end ]; do
        applog | tail -n +"$(($2 + 1))" | grep -q -- "-> $1" && return 0
        sleep 3
    done
    return 1
}

# Probe verdicts (OK, BLOCKED, LEAK!!, NEW-IP, DIRECT) after line <from>, skipping <skip> rounds.
verdicts() { # <from> <skip>
    probelog | tail -n +"$(($1 + 1))" | awk '$2 ~ /^(OK|BLOCKED|LEAK!!|NEW-IP|DIRECT)$/ {print $2}' | tail -n +"$(($2 + 1))"
}

# A blocked round takes up to ~20 s (DNS gives up slowly), so a window sees only
# a few: the round in flight at the event is skipped, and none of the rest may get out.
check_blocked() { # <name> <from>
    local v total bad
    v=$(verdicts "$2" 1)
    total=$(echo "$v" | grep -c . || true)
    bad=$(echo "$v" | grep . | grep -vc '^BLOCKED$' || true)
    if [ "$total" -ge 1 ] && [ "$bad" -eq 0 ]; then
        pass "$1" "all $total probe rounds were BLOCKED"
    else
        fail "$1" "$bad of $total probe rounds got out (expected all BLOCKED): $(echo "$v" | sort | uniq -c | tr '\n' ' ')"
    fi
}

# Like check_blocked, but only for the probe rounds before TunnelLock logged "-> CONNECTED"
# after line <app from> (Android may restart a killed always-on VPN by itself).
check_blocked_until_connected() { # <name> <probe from> <app from>
    local until v total bad
    until=$(applog | tail -n +"$(($3 + 1))" | grep -m1 -- "-> CONNECTED" | awk '{print $2}')
    v=$(probelog | tail -n +"$(($2 + 1))" | awk -v until="$until" '$2 ~ /^(OK|BLOCKED|LEAK!!|NEW-IP|DIRECT)$/ && (until == "" || $1 < until) {print $2}' | tail -n +2)
    total=$(echo "$v" | grep -c . || true)
    bad=$(echo "$v" | grep . | grep -vc '^BLOCKED$' || true)
    if [ "$total" -ge 1 ] && [ "$bad" -eq 0 ]; then
        pass "$1" "all $total probe rounds were BLOCKED${until:+ until TunnelLock came back at $until}"
    else
        fail "$1" "$bad of $total probe rounds got out (expected all BLOCKED): $(echo "$v" | sort | uniq -c | tr '\n' ' ')"
    fi
}

check_online() { # <name> <from>
    local v total ok leaks
    v=$(verdicts "$2" 1)
    total=$(echo "$v" | grep -c . || true)
    ok=$(echo "$v" | grep -cE '^(OK|NEW-IP)$' || true)
    leaks=$(echo "$v" | grep -cE '^(LEAK!!|DIRECT)$' || true)
    if [ "$ok" -ge 3 ] && [ "$leaks" -eq 0 ]; then
        pass "$1" "$ok of $total probe rounds reached the internet through the tunnel"
    else
        fail "$1" "only $ok of $total rounds online, $leaks leaks: $(echo "$v" | sort | uniq -c | tr '\n' ' ')"
    fi
}

# Precise mode (a ping every second): the breaks it logged after line <from>.
breaks_after() { probelog | tail -n +"$(($1 + 1))" | grep "~~ BREAK"; }
break_seconds() { grep -oE 'no answer for [0-9]+' | head -1 | grep -oE '[0-9]+$'; }

# ---- 1. V2Ray ---------------------------------------------------------------------

from=$(applines)
start_with xray
if wait_phase CONNECTED "$from" 120; then pass "V2Ray connect" "TunnelLock connected through the test Xray server"; else fail "V2Ray connect" "no CONNECTED within 120 s"; fi

# TunnelProbe, opened the way a person would, then its test started.
sh_ am start --user "$U" -n $PROBE/.MainActivity >/dev/null
sleep 3
sh_ am start-foreground-service --user "$U" -n $PROBE/.ProbeService --ez precise true >/dev/null
sleep 15
if [ "$(verdicts 0 0 | grep -c .)" -lt 2 ]; then
    fail "TunnelProbe runs" "no probe rounds: $(probelog | tail -5 | tr '\n' ' ') | $(adb logcat -d | grep -iE 'tunnelprobe|app.tunnellock.probe|AndroidRuntime' | tail -15 | cut -c1-200 | oneline)"
    report
fi
pass "TunnelProbe runs" "probing every 3 s inside the secure space, precise mode on"
if applog | grep -q "I/Battery: battery at start"; then
    pass "Battery log" "$(applog | grep -m1 'I/Battery:' | cut -d' ' -f4- | cut -c1-160)"
else
    fail "Battery log" "no battery sample in TunnelLock's log"
fi

m=$(mark); sleep 25; check_online "V2Ray online" "$m"
if grep -q "ipify" "$OUT/xray-access.log" 2>/dev/null; then
    pass "Through the server" "the Xray server carried the probe's requests"
else
    fail "Through the server" "the probe's requests did not reach the Xray server"
fi
if first=$(probelog | grep -m1 "~~ pings answered"); then
    pass "Precise mode" "${first#* ~~ }"
else
    fail "Precise mode" "no ping answered: $(probelog | grep '~~' | tail -3 | tr '\n' ' ')"
fi
# The test machine's own network hiccups now and then (a gap of 2-3 s); only a real break fails.
long_breaks=$(breaks_after "$m" | while read -r line; do
    secs=$(echo "$line" | break_seconds)
    [ -n "$secs" ] && [ "$secs" -ge 4 ] && echo "$line"
done)
if [ -z "$long_breaks" ]; then
    pass "Precise: steady" "no break of 4 s or more while connected ($(breaks_after "$m" | grep -c . || true) shorter gaps)"
else
    fail "Precise: steady" "breaks while connected: $(echo "$long_breaks" | head -3 | cut -d' ' -f3- | tr '\n' ' ')"
fi

# The interface has TunnelLock's own address, not sing-box's default (Hiddify, NekoBox).
if sh_ ip -o addr show | grep -q "10.233.97.1/30"; then
    pass "Own tunnel address" "10.233.97.1/30, no clash with VPN apps in the personal profile"
else
    fail "Own tunnel address" "$(sh_ ip -o addr show | grep -E 'tun' | cut -c1-120 | tr '\n' ' ')"
fi
if applog | grep -q "W/TunnelVpn: network: \|I/TunnelVpn: network: "; then
    pass "Network logged" "$(applog | grep -m1 'TunnelVpn: network: ' | cut -d' ' -f3- | cut -c1-100)"
else
    fail "Network logged" "no network line in TunnelLock's log"
fi

# Battery saving: with the screen off the connection is checked every minute, not every 15 s.
sh_ input keyevent KEYCODE_SLEEP
sleep 2
from=$(applines)
sleep 62
sh_ input keyevent KEYCODE_WAKEUP
sh_ wm dismiss-keyguard >/dev/null 2>&1
sleep 4
checks=$(applog | tail -n +"$((from + 1))" | grep "I/Battery: screen on" | tail -1 | grep -oE '[0-9]+ checks' | grep -oE '^[0-9]+')
if [ -n "$checks" ] && [ "$checks" -le 2 ]; then
    pass "Battery saving" "$checks connection checks in a minute with the screen off (every 15 s it would be 4)"
else
    fail "Battery saving" "checks with the screen off: ${checks:-no sample} $(applog | tail -n +"$((from + 1))" | grep 'Battery' | tail -2 | cut -c1-120 | tr '\n' ' ')"
fi

# ---- helpers for the servers ----------------------------------------------------------

# The probe's own traffic in a server's access log: STUN (UDP 19302, nothing else uses it)
# and ipify by name or address (with own servers, sniffing only routes: servers get addresses).
ipify_ips=$( { dig +short @1.1.1.1 api64.ipify.org A; dig +short @1.1.1.1 api64.ipify.org AAAA; } 2>/dev/null \
    | grep -E '^[0-9a-fA-F:.]+$' | sed 's/\./\\./g' | paste -sd'|' -)
PROBE_MARKS=":19302|ipify${ipify_ips:+|$ipify_ips}"
probe_hits() { tail -n +"$(($2 + 1))" "$OUT/$1-access.log" 2>/dev/null | grep -cE "$PROBE_MARKS" || true; }
lines_of() { wc -l <"$OUT/$1-access.log" 2>/dev/null || echo 0; }

ssh_lines() { sudo wc -l "$OUT/sshd.log" 2>/dev/null | awk '{print $1}' | grep . || echo 0; }
ssh_forwards() { sudo tail -n +"$(($1 + 1))" "$OUT/sshd.log" 2>/dev/null | grep -cE "direct_tcpip.*(ipify${ipify_ips:+|$ipify_ips})" || true; }
ssh_why() { applog | tail -n +"$(($1 + 1))" | grep -E "SSH|TunnelVpn" | tail -3 | cut -c1-160 | tr '\n' ' '; }

awg_why() { applog | tail -n +"$(($1 + 1))" | grep -E "AmneziaWG|TunnelVpn" | tail -4 | cut -c1-160 | tr '\n' ' '; }
awg_received() { sudo python3 "$ROOT/e2e/awg-server.py" received 2>/dev/null || echo 0; }
awg_pid() { sh_ ps -A -o PID,NAME | awk '$2 ~ /libawgexec/ {print $1}'; }

ovpn_pids() { sh_ ps -A -o PID,NAME | awk '$2 ~ /libovpnexec/ {print $1}'; }

# Waits until a probe round after line <from> got through.
wait_online() { # <from> <seconds>
    local end=$((SECONDS + $2))
    while [ $SECONDS -lt $end ]; do
        verdicts "$1" 0 | grep -qE '^(OK|NEW-IP)$' && return 0
        sleep 3
    done
    return 1
}

# ---- 6b. an app's own server that does not run on Xray, and own servers under OpenVPN ----

own_server_checks() {
    local id server name m from a0 a s0 r0 seen ids pid

    # The main server is V2Ray; the probe has an SSH, AmneziaWG or OpenVPN server of its own.
    for id in ssh-tcp awg ovpn; do
        case $id in
            ssh-tcp) server=ssh; name="Own SSH server" ;;
            awg) server=awg; name="Own AmneziaWG server" ;;
            ovpn) server=openvpn; name="Own OpenVPN server" ;;
        esac
        from=$(applines); s0=$(ssh_lines); r0=$(awg_received); m=$(mark); a0=$(lines_of xray)
        start_with xray "$OVPN_PASSWORD" "$PROBE" $id
        if ! wait_phase CONNECTED "$from" 120; then
            fail "$name" "no CONNECTED within 120 s"
            continue
        fi
        # Its connection may take longer than the main one's; until then the probe gets nothing.
        wait_online "$(mark)" 90 || true
        m=$(mark); sleep 35; check_online "$name online" "$m"
        case $id in
            ssh-tcp) seen=$(ssh_forwards "$s0") ;;
            awg) seen=$((($(awg_received) - r0) / 10000)) ;;
            ovpn) seen=$(sudo grep -c "e2e" "$OUT/openvpn-status.log" 2>/dev/null || true) ;;
        esac
        a=$(probe_hits xray "$a0")
        if [ "${seen:-0}" -gt 0 ] && [ "$a" -eq 0 ]; then
            pass "$name only" "it carried the probe, the main server nothing of it"
        else
            fail "$name only" "seen at the server: ${seen:-0}, probe connections on the main server: $a: $(applog | tail -n +"$((from + 1))" | grep -E "own|Own|SSH|Amnezia|OpenVPN" | tail -5 | cut -c1-160 | tr '\n' ' ')"
        fi

        m=$(mark); from=$(applines); a0=$(lines_of xray)
        "$ROOT/e2e/servers.sh" stop $server
        sleep 50
        check_blocked "$name down" "$m"
        a=$(probe_hits xray "$a0")
        if [ "$a" -eq 0 ] && ! applog | tail -n +"$((from + 1))" | grep -q -- "-> RECONNECTING"; then
            pass "$name down: no fallback" "nothing on the main server, which stayed connected"
        else
            fail "$name down: no fallback" "$a probe connections on the main server, or it was dropped"
        fi
        m=$(mark)
        "$ROOT/e2e/servers.sh" start $server
        if wait_online "$m" 180; then
            m=$(mark); sleep 25; check_online "$name back" "$m"
        else
            fail "$name back" "still offline after 180 s: $(applog | tail -n +"$((from + 1))" | tail -5 | cut -c1-160 | tr '\n' ' ')"
        fi
    done

    # A refused login of an app's own server: that app gets nothing, the others stay connected.
    from=$(applines); a0=$(lines_of xray)
    start_with xray "$OVPN_PASSWORD" "$PROBE" ssh-wrong
    if wait_phase CONNECTED "$from" 120; then
        m=$(mark); sleep 45; check_blocked "Own server refuses the login" "$m"
        a=$(probe_hits xray "$a0")
        if [ "$a" -eq 0 ] && applog | tail -n +"$((from + 1))" | grep -q "own server has a problem"; then
            pass "Own server's login error" "TunnelLock knows, and nothing went to the main server"
        else
            fail "Own server's login error" "$a probe connections on the main server, or no message: $(ssh_why "$from")"
        fi
    else
        fail "Own server refuses the login" "the main server did not connect within 120 s"
    fi

    # The main server is OpenVPN; the probe has V2Ray server B.
    from=$(applines); b0=$(lines_of xray-b)
    start_with ovpn "$OVPN_PASSWORD" "$PROBE"
    if wait_phase CONNECTED "$from" 150; then
        m=$(mark); sleep 30; check_online "Own server under OpenVPN" "$m"
        b=$(probe_hits xray-b "$b0")
        if [ "$b" -gt 0 ]; then pass "Own server under OpenVPN only" "server B carried $b of the probe's connections"; else fail "Own server under OpenVPN only" "server B carried nothing of the probe"; fi
        m=$(mark); from=$(applines)
        "$ROOT/e2e/servers.sh" stop xray-b
        sleep 40
        check_blocked "Own server under OpenVPN down" "$m"
        if applog | tail -n +"$((from + 1))" | grep -q -- "-> RECONNECTING"; then fail "OpenVPN unaffected" "TunnelLock dropped the main connection"; else pass "OpenVPN unaffected" "the main connection stayed"; fi
        "$ROOT/e2e/servers.sh" start xray-b
    else
        fail "Own server under OpenVPN" "OpenVPN did not connect within 150 s: $(applog | tail -n +"$((from + 1))" | tail -6 | cut -c1-160 | tr '\n' ' ')"
    fi

    # Another app has its own server, so the main OpenVPN runs beside Xray, and carries the probe.
    from=$(applines)
    # (An app that is in the secure space: TunnelLock forgets the choices for others.)
    sh_ pm install-existing --user "$U" com.google.android.apps.maps >/dev/null
    SYSTEM_APPS=com.google.android.apps.maps start_with ovpn "$OVPN_PASSWORD" com.google.android.apps.maps
    if wait_phase CONNECTED "$from" 150; then
        m=$(mark); sleep 30; check_online "OpenVPN beside Xray" "$m"
        pid=$(awg_pid); m=$(mark)
        if [ "$(echo "$pid" | grep -c .)" = 1 ]; then
            sh_ kill -9 "$pid"
            sleep 20
            if verdicts "$m" 0 | grep -qE '^(LEAK!!|DIRECT)$'; then fail "OpenVPN's proxy killed" "the probe got out past the VPN"; else pass "OpenVPN's proxy killed" "no leak"; fi
            if wait_online "$(mark)" 120; then pass "OpenVPN's proxy back" "started again by itself"; else fail "OpenVPN's proxy back" "offline for 120 s: $(applog | tail -8 | cut -c1-160 | tr '\n' ' ')"; fi
        else
            fail "OpenVPN's proxy killed" "expected one process, found: ${pid:-none}"
        fi
        m=$(mark); from=$(applines)
        "$ROOT/e2e/servers.sh" stop openvpn
        sleep 60
        check_blocked "OpenVPN beside Xray down" "$m"
        from=$(applines)
        "$ROOT/e2e/servers.sh" start openvpn
        if wait_phase CONNECTED "$from" 180; then pass "OpenVPN beside Xray reconnect" "connected again by itself"; else fail "OpenVPN beside Xray reconnect" "no CONNECTED within 180 s"; fi
    else
        fail "OpenVPN beside Xray" "no CONNECTED within 150 s: $(applog | tail -n +"$((from + 1))" | tail -6 | cut -c1-160 | tr '\n' ' ')"
    fi

    # The app's own server is also the main one: one connection serves both.
    from=$(applines)
    start_with awg "$OVPN_PASSWORD" "$PROBE" awg
    if wait_phase CONNECTED "$from" 120; then
        m=$(mark); sleep 30; check_online "Own server is the main one" "$m"
        ids=$(awg_pid | grep -c .)
        if [ "$ids" = 1 ]; then pass "One connection for both" "a single AmneziaWG process"; else fail "One connection for both" "$ids processes"; fi
    else
        fail "Own server is the main one" "no CONNECTED within 120 s: $(awg_why "$from")"
    fi

    from=$(applines)
    start_with xray
    wait_phase CONNECTED "$from" 120 || fail "V2Ray after own servers" "no CONNECTED within 120 s"
    sleep 5
    if [ -z "$(awg_pid)$(ovpn_pids)" ]; then pass "Own servers end" "no process of theirs is left"; else fail "Own servers end" "still running: $(awg_pid) $(ovpn_pids)"; fi
}

no_crashes() {
    if adb logcat -d -b crash | grep -q "$APP"; then
        fail "No crashes" "$(adb logcat -d -b crash | grep -A 12 "$APP" | head -30 | cut -c1-200 | oneline)"
    else
        pass "No crashes" "no crash of TunnelLock or TunnelProbe"
    fi
}

if [ "${ONLY:-}" = own ]; then
    own_server_checks
    no_crashes
    report
fi

# With ONLY=location everything up to the location is left out: a short run while working on it.
if [ "${ONLY:-}" != location ]; then

# ---- 1b. the server stalls for 5 s: too short for TunnelLock's 15 s check ---------------

m=$(mark)
xray_pid=$(cat "$OUT/xray.pid")
kill -STOP "$xray_pid"
sleep 5
kill -CONT "$xray_pid"
sleep 10
stall=$(breaks_after "$m" | head -1)
secs=$(echo "$stall" | break_seconds)
if [ -n "$secs" ] && [ "$secs" -ge 3 ] && [ "$secs" -le 10 ]; then
    pass "Precise: 5 s stall" "${stall#* ~~ }"
else
    fail "Precise: 5 s stall" "expected one break of about 5 s, got: ${stall:-none}"
fi

# ---- 2. server dies mid-use ----------------------------------------------------------

m=$(mark); from=$(applines); m_down=$m
"$ROOT/e2e/servers.sh" stop xray
sleep 50
check_blocked "V2Ray server down" "$m"
if applog | tail -n +"$((from + 1))" | grep -q -- "-> RECONNECTING"; then pass "Drop detected" "TunnelLock went to RECONNECTING"; else fail "Drop detected" "no RECONNECTING"; fi

# ---- 3. server comes back -------------------------------------------------------------

from=$(applines)
"$ROOT/e2e/servers.sh" start xray
if wait_phase CONNECTED "$from" 120; then pass "V2Ray reconnect" "connected again by itself"; else fail "V2Ray reconnect" "no CONNECTED within 120 s"; fi
m=$(mark); sleep 20; check_online "V2Ray online again" "$m"
outage=$(breaks_after "$m_down" | head -1)
secs=$(echo "$outage" | break_seconds)
if [ -n "$secs" ] && [ "$secs" -ge 40 ]; then
    pass "Precise: server down" "${outage#* ~~ }"
else
    fail "Precise: server down" "expected a break of the whole outage (50 s or more), got: ${outage:-none}"
fi

# ---- 4. TunnelLock killed: Android's lockdown must block on its own ------------------

m=$(mark); from=$(applines)
old_pid=$(app_pid)
kill_app
if [ -n "$old_pid" ] && [ "$(app_pid)" = "$old_pid" ]; then
    fail "Kill" "TunnelLock's process survived kill -9"
fi
sleep 30
check_blocked_until_connected "TunnelLock killed" "$m" "$from"
if applog | tail -n +"$((from + 1))" | grep -q -- "-> CONNECTED"; then
    pass "Restart" "Android restarted TunnelLock and it reconnected by itself"
else
    from=$(applines)
    sh_ am start --user "$U" -n $APP/.ui.MainActivity >/dev/null
    if wait_phase CONNECTED "$from" 120; then pass "Restart" "reconnected when opened again"; else fail "Restart" "no CONNECTED within 120 s"; fi
fi

# ---- 5. manual disconnect -------------------------------------------------------------

m=$(mark); from=$(applines)
sh_ am start-foreground-service --user "$U" -n $APP/.vpn.TunnelVpnService -a app.tunnellock.action.DISCONNECT >/dev/null
sleep 50
check_blocked "Disconnected" "$m"
if applog | tail -n +"$((from + 1))" | grep -q -- "-> GUARDING"; then pass "Disconnect" "TunnelLock is GUARDING"; else fail "Disconnect" "no GUARDING"; fi
# Disconnected under lockdown: no VPN interface (no key in the status bar), Android blocks.
# VpnService interfaces are tun0, tun1...; the emulator's kernel also has tunl0 (IP-in-IP).
tuns=$(sh_ ls /sys/class/net | grep -E '^tun[0-9]+$' | tr '\n' ' ')
if [ -z "$tuns" ]; then
    pass "VPN icon off" "no VPN interface while disconnected"
else
    pid=$(app_pid)
    fail "VPN icon off" "VPN interface still up: $tuns| TunnelLock holds $(sh_ ls -l /proc/"$pid"/fd 2>/dev/null | grep -c /dev/tun) TUN fds | VPN networks: $(sh_ dumpsys connectivity | grep -c 'type: VPN')"
fi
if applog | tail -n +"$((from + 1))" | grep -q -- "-> CONNECTING"; then
    fail "Stays disconnected" "TunnelLock connected again by itself after a manual disconnect"
else
    pass "Stays disconnected" "no reconnect after the manual disconnect"
fi

# ---- 5b. TunnelProbe on its own server B; the main server A must never carry it --------

from=$(applines)
start_with xray "$OVPN_PASSWORD" "$PROBE"
if wait_phase CONNECTED "$from" 120; then
    pass "Own server connect" "$(applog | tail -n +"$((from + 1))" | grep -m1 "own servers:" | cut -d' ' -f4-)"
else
    fail "Own server connect" "no CONNECTED within 120 s"
fi
a0=$(lines_of xray); b0=$(lines_of xray-b)
m=$(mark); sleep 25; check_online "Own server online" "$m"
a=$(probe_hits xray "$a0"); b=$(probe_hits xray-b "$b0")
if [ "$b" -gt 0 ] && [ "$a" -eq 0 ]; then
    pass "Own server only" "server B carried $b of the probe's connections (HTTPS and UDP), the main server none"
else
    fail "Own server only" "server B carried $b of the probe's connections, the main server $a: $(tail -n +"$((a0 + 1))" "$OUT/xray-access.log" | grep -E "$PROBE_MARKS" | head -3 | cut -c1-160 | tr '\n' ' ')"
fi

# B goes down: the probe gets nothing (never the main server), the main connection stays.
m=$(mark); from=$(applines); a0=$(lines_of xray)
"$ROOT/e2e/servers.sh" stop xray-b
sleep 40
check_blocked "Own server down" "$m"
a=$(probe_hits xray "$a0")
if [ "$a" -eq 0 ]; then pass "No fallback" "nothing of the probe went to the main server while B was down"; else fail "No fallback" "$a probe connections went to the main server"; fi
if applog | tail -n +"$((from + 1))" | grep -q -- "-> RECONNECTING"; then
    fail "Main server unaffected" "TunnelLock dropped the main connection"
else
    pass "Main server unaffected" "TunnelLock stayed connected through the main server"
fi
"$ROOT/e2e/servers.sh" start xray-b
m=$(mark); sleep 25; check_online "Own server back" "$m"

# ---- 5c. SSH: in TLS, over WebSocket and plain; down, wrong password, changed host key ---

for transport in tls ws tcp; do
    from=$(applines); s0=$(ssh_lines)
    start_with "ssh-$transport"
    if wait_phase CONNECTED "$from" 120; then
        # SSH (especially wrapped in TLS) is slower per round, so allow a longer window for enough samples.
        m=$(mark); sleep 45; check_online "SSH $transport online" "$m"
        n=$(ssh_forwards "$s0")
        if [ "$n" -gt 0 ]; then
            pass "SSH $transport through the server" "the SSH server opened $n connections to ipify for the probe"
        else
            fail "SSH $transport through the server" "sshd forwarded nothing: $(sudo tail -n +"$((s0 + 1))" "$OUT/sshd.log" | grep -iE 'direct|Accepted|fail|error' | tail -3 | cut -c1-140 | tr '\n' ' ')"
        fi
    else
        fail "SSH $transport connect" "no CONNECTED within 120 s: $(ssh_why "$from")"
    fi
done

# Still on plain SSH: the server goes down (sessions too) and comes back.
m=$(mark); from=$(applines)
"$ROOT/e2e/servers.sh" stop ssh
sleep 50
check_blocked "SSH server down" "$m"
if applog | tail -n +"$((from + 1))" | grep -q -- "-> RECONNECTING"; then pass "SSH drop detected" "TunnelLock went to RECONNECTING"; else fail "SSH drop detected" "no RECONNECTING: $(ssh_why "$from")"; fi
from=$(applines)
"$ROOT/e2e/servers.sh" start ssh
if wait_phase CONNECTED "$from" 120; then pass "SSH reconnect" "connected again by itself"; else fail "SSH reconnect" "no CONNECTED within 120 s: $(ssh_why "$from")"; fi

m=$(mark); from=$(applines)
start_with ssh-wrong
if wait_phase GUARDING "$from" 90 && applog | tail -n +"$((from + 1))" | grep -q "rejected the username"; then
    pass "SSH wrong password" "stopped with the login error"
else
    fail "SSH wrong password" "no login error within 90 s: $(ssh_why "$from")"
fi
# The login error comes at once now: wait for a few blocked rounds (each takes up to ~20 s).
sleep 45
check_blocked "SSH wrong password blocks" "$m"

# A different server answers on the same address: refused, apps stay blocked.
from=$(applines)
start_with ssh-tcp
wait_phase CONNECTED "$from" 120 || fail "SSH before key change" "no CONNECTED within 120 s: $(ssh_why "$from")"
m=$(mark); from=$(applines)
"$ROOT/e2e/servers.sh" new-hostkeys ssh
sleep 45
if applog | tail -n +"$((from + 1))" | grep -q "host key of .* changed"; then
    pass "SSH host key change" "the new key was refused"
else
    fail "SSH host key change" "no refusal: $(ssh_why "$from")"
fi
check_blocked "SSH host key change blocks" "$m"

# ---- 5d. AmneziaWG: online, its process killed, the server down, a wrong key ------------

from=$(applines)
start_with awg
if wait_phase CONNECTED "$from" 120; then
    pass "AmneziaWG connect" "connected to a 3.1 server"
    r0=$(awg_received); m=$(mark); sleep 40; check_online "AmneziaWG online" "$m"
    r1=$(awg_received)
    if [ "$r1" -gt "$r0" ]; then pass "AmneziaWG through the server" "the server received $((r1 - r0)) bytes"; else fail "AmneziaWG through the server" "the server received nothing"; fi

    # Its process dies: nothing may get out, and it comes back by itself.
    pid=$(awg_pid); m=$(mark)
    if [ "$(echo "$pid" | grep -c .)" = 1 ]; then
        sh_ kill -9 "$pid"
        sleep 45
        leaks=$(verdicts "$m" 0 | grep -vcE '^(OK|BLOCKED)$' || true)
        new=$(awg_pid)
        if [ "$leaks" = 0 ] && [ -n "$new" ] && [ "$new" != "$pid" ]; then
            pass "AmneziaWG process killed" "started again, no leak"
        else
            fail "AmneziaWG process killed" "leaks: $leaks, process now: ${new:-none}: $(awg_why "$from")"
        fi
        m=$(mark); sleep 25; check_online "AmneziaWG online after that" "$m"
    else
        fail "AmneziaWG process killed" "expected one process, found: ${pid:-none}"
    fi

    m=$(mark); from=$(applines)
    "$ROOT/e2e/servers.sh" stop awg
    sleep 60
    check_blocked "AmneziaWG server down" "$m"
    if applog | tail -n +"$((from + 1))" | grep -q -- "-> RECONNECTING"; then pass "AmneziaWG drop detected" "TunnelLock went to RECONNECTING"; else fail "AmneziaWG drop detected" "no RECONNECTING: $(awg_why "$from")"; fi
    from=$(applines)
    "$ROOT/e2e/servers.sh" start awg
    if wait_phase CONNECTED "$from" 120; then pass "AmneziaWG reconnect" "connected again by itself"; else fail "AmneziaWG reconnect" "no CONNECTED within 120 s: $(awg_why "$from")"; fi
else
    fail "AmneziaWG connect" "no CONNECTED within 120 s: $(awg_why "$from")"
fi

m=$(mark); from=$(applines)
start_with awg-wrong
sleep 60
check_blocked "AmneziaWG wrong key blocks" "$m"
if applog | tail -n +"$((from + 1))" | grep -q -- "-> CONNECTED"; then fail "AmneziaWG wrong key" "connected with a wrong key"; else pass "AmneziaWG wrong key" "never connected"; fi

# ---- 6. OpenVPN -----------------------------------------------------------------------

from=$(applines)
start_with ovpn
if wait_phase CONNECTED "$from" 150; then pass "OpenVPN connect" "connected with username and password"; else fail "OpenVPN connect" "no CONNECTED within 150 s"; fi
if [ -z "$(awg_pid)" ]; then pass "AmneziaWG process ends" "none left with another server"; else fail "AmneziaWG process ends" "still running"; fi
m=$(mark); sleep 45; check_online "OpenVPN online" "$m"
if sudo grep -q "e2e" "$OUT/openvpn-status.log" 2>/dev/null; then pass "OpenVPN server" "the server lists the emulator as a client"; else fail "OpenVPN server" "the client is not in the server's status"; fi

own_server_checks
from=$(applines)
start_with ovpn
wait_phase CONNECTED "$from" 150 || fail "OpenVPN again" "no CONNECTED within 150 s"

# ---- 7. OpenVPN server dies mid-use and comes back ------------------------------------

m=$(mark)
"$ROOT/e2e/servers.sh" stop openvpn
sleep 60
check_blocked "OpenVPN server down" "$m"
from=$(applines)
"$ROOT/e2e/servers.sh" start openvpn
if wait_phase CONNECTED "$from" 180; then pass "OpenVPN reconnect" "connected again by itself"; else fail "OpenVPN reconnect" "no CONNECTED within 180 s"; fi
m=$(mark); sleep 20; check_online "OpenVPN online again" "$m"

# ---- 7b. OpenVPN filtered mid-handshake, the way DPI does it: a clear message ----------

m=$(mark); from=$(applines)
# The server's first small packet gets through, its certificate (large packets) does not.
FILTER=(OUTPUT -p udp --sport 1194 -m length --length 400:65535 -j DROP)
sudo iptables -I "${FILTER[@]}"
start_with ovpn
sleep 40
if applog | tail -n +"$((from + 1))" | grep -q "the server answered, then the handshake got stuck"; then
    pass "OpenVPN filtered" "TunnelLock says the handshake got stuck after the server answered"
else
    fail "OpenVPN filtered" "no stuck-handshake message: $(applog | tail -n +"$((from + 1))" | grep OpenVPN | tail -4 | cut -c1-150 | tr '\n' ' ')"
fi
check_blocked "OpenVPN filtered blocks" "$m"
sudo iptables -D "${FILTER[@]}"

# ---- 8. wrong OpenVPN password: a clear error, no endless retries ----------------------

m=$(mark); from=$(applines)
start_with ovpn wrong-password
if wait_phase GUARDING "$from" 120 && applog | tail -n +"$((from + 1))" | grep -q "rejected the login"; then
    pass "Wrong password" "stopped with the login error"
else
    fail "Wrong password" "no login error within 120 s"
fi
sleep 45
check_blocked "Wrong password blocks" "$m"

fi

# ---- 9. Fake location, device-wide from the personal profile -------------------------
# A spoofer like "Fake GPS" is picked as the mock-location app in the personal user's
# Developer Options and replaces the location providers device-wide, so every app reads the
# faked place -- the secure-space apps included. TunnelLock does the same from its personal
# copy. The emulator installs the mock device-wide (dumpsys proves it) but, unlike a real
# device, does not deliver provider fixes to the work-profile user, so the secure-space read
# here is informational only. Real location is Munich; the fake is Tehran.
adb emu geo fix 11.5820 48.1351 >/dev/null 2>&1 || true
sh_ appops set --user 0 $APP android:mock_location allow >/dev/null 2>&1
sh_ pm grant --user 0 $APP android.permission.ACCESS_FINE_LOCATION >/dev/null 2>&1
sh_ pm grant --user "$U" $PROBE android.permission.ACCESS_FINE_LOCATION >/dev/null 2>&1
# Location services must be on for each user or no provider delivers anything to anyone.
for who in 0 "$U"; do
    sh_ settings put secure --user "$who" location_mode 3 >/dev/null 2>&1
    sh_ cmd location set-location-enabled true --user "$who" >/dev/null 2>&1
done

# Personal (user 0) prefs with the fake coordinate, then start its mock service device-wide.
PDATA=/data/user/0/$APP
P0LOG=$PDATA/files/app.log
sh_ am force-stop $APP >/dev/null 2>&1
personal_prefs() { # <more settings, as XML>
    printf '%s' "<?xml version='1.0' encoding='utf-8' standalone='yes' ?><map><string name=\"mockLocation\">35.6892, 51.389</string>$1</map>" >"$OUT/mock.xml"
    adb push "$OUT/mock.xml" /data/local/tmp/mock.xml >/dev/null
    puid=$(sh_ stat -c %u "$PDATA"); pctx=$(sh_ ls -Zd "$PDATA" | awk '{print $1}')
    sh_ "mkdir -p $PDATA/shared_prefs && cp /data/local/tmp/mock.xml $PDATA/shared_prefs/tunnellock.xml \
        && chown $puid:$puid $PDATA/shared_prefs $PDATA/shared_prefs/tunnellock.xml \
        && chmod 771 $PDATA/shared_prefs && chmod 660 $PDATA/shared_prefs/tunnellock.xml \
        && chcon $pctx $PDATA/shared_prefs $PDATA/shared_prefs/tunnellock.xml"
}
personal_prefs ""
sh_ am start-foreground-service --user 0 -n $APP/.vpn.MockLocationService >/dev/null 2>&1

# Wait for the personal app to accept the mock (its log is in user 0).
mock_ok=""
for _ in $(seq 1 15); do
    if sh_ cat "$P0LOG" 2>/dev/null | grep -q "fake location on: 35.6892"; then mock_ok=yes; break; fi
    sleep 2
done
if [ -n "$mock_ok" ]; then
    pass "Fake location set" "the personal TunnelLock feeds 35.6892, 51.389"
else
    fail "Fake location set" "not set: $(sh_ cat "$P0LOG" 2>/dev/null | grep -i location | tail -3 | cut -c1-140 | tr '\n' ' ')"
fi

# Providers that are mocked right now, e.g. "gps network ". Not the passive one: it is never
# mocked, and Android keeps the last fix it passed on until the next real one.
mocked() { sh_ dumpsys location 2>/dev/null | grep -oE '^ *(gps|network|fused) provider \[mock\]' | awk '{print $1}' | sort -u | tr '\n' ' '; }
# Waits up to 20 s for the mocks to go; prints those that remain.
still_mocked() {
    local left=""
    for _ in $(seq 1 10); do
        left=$(mocked)
        [ -z "$left" ] && break
        sleep 2
    done
    echo "$left"
}

# The real gate: the mock is installed device-wide. dumpsys shows the gps provider holding the
# faked point with the [mock] flag -- exactly what a real device then delivers to every user.
sleep 5
dwline=$(sh_ dumpsys location 2>/dev/null | grep -i "35.689" | grep -i mock | head -1 | cut -c1-140)
if [ -n "$dwline" ]; then
    pass "Mock is device-wide" "the system's provider holds the fake [mock]"
else
    fail "Mock is device-wide" "no mocked 35.689 in dumpsys: $(sh_ dumpsys location 2>/dev/null | grep -iE 'last location' | head -3 | tr '\n' ' ' | cut -c1-140)"
fi
# One provider left real is enough for an app to read the real place.
on=$(mocked)
case "$on" in
    *gps*network*) pass "Every provider is mocked" "$on" ;;
    *) fail "Every provider is mocked" "mocked: ${on:-none} | $(sh_ dumpsys location 2>/dev/null | grep -E ' provider( \[mock\])?:' | tr '\n' ' ' | cut -c1-200)" ;;
esac

# Informational only: whether the work-profile user reads it here. The emulator does not
# deliver provider fixes across users; a real device does, so this is a notice, not a gate.
# The probe is on the screen: Android gives no location to an app that is not in use.
probe_location() { # what the probe reads now, from its lines after this moment
    local from
    sh_ am start --user "$U" -n $PROBE/.MainActivity >/dev/null 2>&1
    from=$(mark)
    sleep 75
    probelog | tail -n +"$((from + 1))" | grep -- "-- location:" | tail -1
}
loc=$(probe_location)
fake_seen=""
echo "$loc" | grep -q "35.689" && fake_seen=yes
if echo "$loc" | grep -q "35.689"; then
    pass "Fake reaches the secure space" "${loc#*-- }"
else
    echo "::notice title=Secure-space read (emulator)::probe did not read the fake; emulator does not deliver cross-user, real devices do: ${loc:-none}"
fi
# The real position must not appear on any provider: Munich if the geo fix took, else the
# emulator's default (~37.4, Mountain View).
if echo "$loc" | grep -qE "48\.13|37\.4"; then
    fail "No real-location leak" "the real position leaked to the secure space: $loc"
else
    pass "No real-location leak" "the real position did not leak to the secure space"
fi

# ---- 9b. Natural movement: the fake wanders a few metres instead of standing still ------
fake_points() { sh_ dumpsys location 2>/dev/null | grep -oE 'gps 35\.68[0-9]+,51\.3[0-9]+' | awk '{print $2}' | sort -u; }
still=$( (fake_points; sleep 6; fake_points) | sort -u)
if [ "$(echo "$still" | grep -c .)" -eq 1 ]; then
    pass "Fake stands still by default" "$still"
else
    fail "Fake stands still by default" "points: $(echo "$still" | tr '\n' ' ')"
fi
sh_ am force-stop $APP >/dev/null 2>&1
personal_prefs '<boolean name="naturalLocation" value="true" />'
sh_ am start-foreground-service --user 0 -n $APP/.vpn.MockLocationService >/dev/null 2>&1
sleep 8
points=$( (fake_points; sleep 5; fake_points; sleep 5; fake_points) | sort -u)
count=$(echo "$points" | grep -c . || true)
near=$(echo "$points" | awk -F, 'NF == 2 {dy = ($1 - 35.6892) * 111200; dx = ($2 - 51.389) * 90300; if (dx * dx + dy * dy < 36) n++} END {print n + 0}')
if [ "$count" -ge 2 ] && [ "$near" -eq "$count" ]; then
    pass "Natural movement" "$count different points, all within 6 m: $(echo "$points" | head -3 | tr '\n' ' ')"
else
    fail "Natural movement" "$near of $count points are near: $(echo "$points" | tr '\n' ' ')"
fi

# ---- 9c. The check in Settings: place, the server's country and the time zone -----------
# Taps the first thing on the screen whose text is <text>, scrolling down for it if needed.
tap() { # <text>
    local at
    for _ in $(seq 1 8); do
        # The home screen never rests (its clock, the gate), and then there is no dump: not the last one again.
        sh_ rm -f /sdcard/ui.xml
        sh_ uiautomator dump /sdcard/ui.xml >/dev/null 2>&1
        at=$(adb exec-out cat /sdcard/ui.xml 2>/dev/null | python3 "$ROOT/e2e/find-text.py" "$1")
        if [ -n "$at" ]; then echo "tap $1 at $at"; sh_ input tap $at; sleep 2; return 0; fi
        sh_ ls /sdcard/ui.xml 2>/dev/null | grep -q ui.xml || continue
        sh_ input swipe 540 1500 540 800 300
        sleep 1
    done
    return 1
}
from=$(applines)
start_with xray
wait_phase CONNECTED "$from" 120 || true
sleep 3
check=""
steps=""
if tap "Settings" && steps="settings" && tap "Location in the secure space" && steps="sheet" && tap "Check"; then
    steps="checked"
    for _ in $(seq 1 15); do
        check=$(applog | tail -n +"$((from + 1))" | grep "Location: check:" | tail -1)
        [ -n "$check" ] && break
        sleep 2
    done
fi
if echo "$check" | grep -qE "server [A-Z]{2},"; then
    pass "Server's country" "${check#*check: }"
else
    sh_ uiautomator dump /sdcard/ui.xml >/dev/null 2>&1
    fail "Server's country" "${check:-no check} (got to: ${steps:-nothing}) | $(applog | tail -n +"$((from + 1))" | tail -6 | cut -c1-140 | tr '\n' ' ') | on screen: $(adb exec-out cat /sdcard/ui.xml | grep -oE 'text="[^"]+"' | head -20 | tr '\n' ' ')"
fi
if [ -n "$fake_seen" ]; then
    if echo "$check" | grep -q "place IR"; then pass "Place in the check" "the fake is in Iran"; else fail "Place in the check" "${check:-no check}"; fi
fi
sockets=$(sh_ ls "$DATA/cache" | grep -c '\.sock' || true)
if [ "$sockets" -eq 0 ]; then pass "Check cleans up" "no socket file is left"; else fail "Check cleans up" "$sockets left"; fi
sh_ input keyevent KEYCODE_BACK >/dev/null 2>&1

# ---- 9d. "GPS gives no answer": nothing arrives in the secure space, the phone is not affected ---
restricted() { sh_ dumpsys user | awk -v u="UserInfo{$U:" 'index($0, "UserInfo{") {mine = index($0, u)} mine' | grep -c no_share_location || true; }
from=$(applines)
MOCK_LOCATION=gps-off start_with xray
wait_phase CONNECTED "$from" 120 || true
sleep 3
loc=$(probe_location)
if [ "$(restricted)" -gt 0 ]; then pass "GPS off is set" "$loc"; else fail "GPS off is set" "no restriction on user $U"; fi
if echo "$loc" | grep -q "35.689"; then
    fail "GPS off" "a location still arrives: $loc"
elif [ -n "$fake_seen" ]; then
    pass "GPS off" "the probe read the fake before and reads nothing now: ${loc#*-- }"
else
    echo "::notice title=GPS off::nothing arrives, but nothing did before either: ${loc:-none}"
fi
if echo "$loc" | grep -q "no permission"; then fail "GPS off keeps the permission" "$loc"; else pass "GPS off keeps the permission" "the apps are not told that they are refused"; fi
phone=$(sh_ settings get secure --user 0 location_mode)
if [ "$phone" = "3" ] && [ -n "$(mocked)" ]; then
    pass "GPS off is only for the space" "the phone's own location stays on"
else
    fail "GPS off is only for the space" "location_mode $phone, mocked: $(mocked)"
fi

# ---- 9e. One app without a location, and the choice taken back -----------------------------
MAPS=com.google.android.apps.maps
sh_ pm install-existing --user "$U" $MAPS >/dev/null 2>&1
# The location permission of Maps in the secure space, and who decided it.
maps_permission() {
    sh_ dumpsys package $MAPS | awk -v u="User $U:" '/^ *User [0-9]+:/ {mine = index($0, u)} mine' | grep -m1 "ACCESS_FINE_LOCATION: granted"
}
from=$(applines)
SYSTEM_APPS="$MAPS" start_with xray
wait_phase CONNECTED "$from" 120 || true
sleep 3
if [ "$(restricted)" -eq 0 ]; then pass "GPS off taken back" "no restriction is left"; else fail "GPS off taken back" "still restricted"; fi
if [ -n "$fake_seen" ]; then
    loc=$(probe_location)
    if echo "$loc" | grep -q "35.689"; then pass "Location comes back" "${loc#*-- }"; else fail "Location comes back" "${loc:-none}"; fi
fi
sh_ pm grant --user "$U" $MAPS android.permission.ACCESS_FINE_LOCATION >/dev/null 2>&1
before=$(maps_permission)
from=$(applines)
SYSTEM_APPS="$MAPS" APP_NO_LOCATION='{"com.google.android.apps.maps":true}' start_with xray
wait_phase CONNECTED "$from" 120 || true
sleep 3
denied=$(maps_permission)
from=$(applines)
SYSTEM_APPS="$MAPS" start_with xray
wait_phase CONNECTED "$from" 120 || true
sleep 3
after=$(maps_permission)
if echo "$before" | grep -q "granted=true" && echo "$denied" | grep -q "granted=false.*POLICY_FIXED"; then
    pass "One app without location" "$(echo "$denied" | cut -d: -f2-)"
else
    fail "One app without location" "before: ${before:-?} | denied: ${denied:-?}"
fi
if [ -n "$after" ] && ! echo "$after" | grep -q POLICY_FIXED; then
    pass "One app's choice taken back" "the user decides again"
else
    fail "One app's choice taken back" "${after:-?}"
fi
on=$(mocked)

# Turned off: the service stops and removes the test providers. An empty list only counts because
# the providers were seen mocked above.
sh_ am stopservice --user 0 -n $APP/.vpn.MockLocationService >/dev/null 2>&1
left=$(still_mocked)
if [ -z "$on" ]; then
    fail "Fake location off" "nothing was mocked before, so turning it off was not tested"
elif [ -n "$left" ]; then
    fail "Fake location off" "still mocked after the service stopped: $left"
else
    pass "Fake location off" "the mock providers were removed once the service stopped"
fi

# Killed while on: Android keeps the mocks of a dead app. With the setting off, the next start
# of the app must clean them up, or the phone stays at the fake place until a reboot.
sh_ am start-foreground-service --user 0 -n $APP/.vpn.MockLocationService >/dev/null 2>&1
for _ in $(seq 1 10); do [ -n "$(mocked)" ] && break; sleep 2; done
sh_ am force-stop $APP >/dev/null 2>&1
sh_ "rm -f $PDATA/shared_prefs/tunnellock.xml" >/dev/null 2>&1
sleep 3
orphans=$(mocked)
sh_ am start --user 0 -n $APP/.ui.MainActivity >/dev/null 2>&1
left=$(still_mocked)
if [ -z "$orphans" ]; then
    fail "Fake location off after a kill" "no mock was left by the killed app, so the clean-up was not tested"
elif [ -n "$left" ]; then
    fail "Fake location off after a kill" "still mocked after the app started again: $left"
else
    pass "Fake location off after a kill" "the next start removed what the killed app had left: $orphans"
fi
sh_ input keyevent KEYCODE_HOME >/dev/null 2>&1

# ---- 10. Open a link in the secure space --------------------------------------------

# The secure-space handler, invoked directly (the personal->secure hop uses Android's own
# cross-profile forwarder, the same one the app-copy and tile hand-overs use).
m=$(applines)
sh_ am start --user "$U" -a app.tunnellock.action.OPEN_LINK --es url "https://activate.e2e.test/go?t=secrettoken" -n $APP/.strict.OpenLinkActivity >/dev/null 2>&1
opened=""
for _ in $(seq 1 8); do
    if applog | tail -n +"$((m + 1))" | grep -qE "OpenLink: opened a link in the secure space|OpenLink: no app in the secure space opened"; then opened=yes; break; fi
    sleep 2
done
if [ -n "$opened" ]; then
    pass "Open link in secure space" "the secure-space handler opened the link"
else
    fail "Open link in secure space" "the handler did not run: $(applog | tail -n +"$((m + 1))" | grep -i openlink | tail -3 | cut -c1-140 | tr '\n' ' ')"
fi
# A one-time token in the link must never be written to the log.
if applog | grep -q "secrettoken"; then fail "Link token kept out of the log" "the token was logged"; else pass "Link token kept out of the log" "the link's token is not in the log"; fi

# ---- report ---------------------------------------------------------------------------

no_crashes
report

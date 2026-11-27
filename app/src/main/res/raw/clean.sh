# Clean phone: runs as the adb "shell" user through Shizuku.
# Output lines are shown as-is in the app.

# Set by the app above this line: HOGS (apps to stop + keep blocked), UNBLOCK (apps
# unticked since last run), CLEAR_CACHES and KILL_BG (1/0 from the Options switches).

ram_kb() { awk '/MemAvailable/ {print $2}' /proc/meminfo; }
free_kb() { df -k /data | awk 'NR==2 {print $4}'; }
gb() { awk -v k="$1" 'BEGIN { printf "%.1f GB", k/1048576 }'; }
mb() { awk -v k="$1" 'BEGIN { if (k < 0) k = 0; if (k >= 1048576) printf "%.1f GB", k/1048576; else printf "%d MB", k/1024 }'; }

ram0=$(ram_kb); disk0=$(free_kb)

if [ "$CLEAR_CACHES" = 1 ]; then
  echo "@step Clearing app caches. On older phones this can take a few minutes…"
  pm trim-caches 999G >/dev/null 2>&1
fi

[ -n "$HOGS$UNBLOCK" ] && echo "@step Stopping the apps you chose to block…"

b=0
for p in $HOGS; do
  pm path "$p" >/dev/null 2>&1 || continue
  cmd appops set "$p" RUN_ANY_IN_BACKGROUND ignore
  am force-stop "$p"
  b=$((b + 1))
done

u=0
for p in $UNBLOCK; do
  pm path "$p" >/dev/null 2>&1 || continue
  cmd appops set "$p" RUN_ANY_IN_BACKGROUND allow
  u=$((u + 1))
done

# Kill cached background processes (Android restarts what it needs)
if [ "$KILL_BG" = 1 ]; then
  echo "@step Closing background apps…"
  am kill-all
  sleep 3
fi

ram1=$(ram_kb); disk1=$(free_kb)


echo "Storage freed: $(mb $((disk1 - disk0)))  ($(gb $disk1) free)"
echo "RAM freed: $(mb $((ram1 - ram0)))  ($(gb $ram1) available)"
[ "$CLEAR_CACHES" = 1 ] && echo "App caches cleared"
echo "Background apps stopped + kept blocked: $b"
[ $u -gt 0 ] && echo "Allowed in background again: $u"
echo "Up since: $(uptime -s 2>/dev/null || uptime | sed 's/,.*load.*//; s/^ *//')"

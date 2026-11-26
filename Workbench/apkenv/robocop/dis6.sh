cd "$(dirname "$0")"
arm-linux-gnueabi-objdump -d --start-address=0x6cb78 --stop-address=0x6cd50 apkenv | grep -E "^ +[0-9a-f]+:" | grep -E "sl|r5" | head -30
strings -t x apkenv | grep -iE "getClass|getName\b|UN-JAVA|UNHANDLED obj" | head

cd "$(dirname "$0")"
arm-linux-gnueabi-objdump -d --start-address=0x6cd50 --stop-address=0x6cd88 apkenv | grep -E "^ +[0-9a-f]+:"
arm-linux-gnueabi-objdump -d --start-address=0x6d42c --stop-address=0x6d44c apkenv | grep -E "^ +[0-9a-f]+:"

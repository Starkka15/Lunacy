cd "$(dirname "$0")"
arm-linux-gnueabi-objdump -d --start-address=0x6d440 --stop-address=0x6d4f0 apkenv | grep -E "^ +[0-9a-f]+:"
echo ---; arm-linux-gnueabi-objdump -d --start-address=0x65e78 --stop-address=0x65ed4 apkenv | grep -E "^ +[0-9a-f]+:"

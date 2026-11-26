cd "$(dirname "$0")"
arm-linux-gnueabi-addr2line -f -i -e apkenv 0x65ecc 0x6e514
# calls to un_new_obj inside unity_call_object
s=$(awk '$3=="unity_call_object"{print $1}' nm.txt); e=$(awk -v s=$s 'f{print $1; exit} $1==s{f=1}' nm.txt)
echo "unity_call_object $s-$e"
arm-linux-gnueabi-objdump -d --start-address=0x$s --stop-address=0x$e apkenv | grep -c "bl.*<"
arm-linux-gnueabi-objdump -d --start-address=0x$s --stop-address=0x$e apkenv | grep "un_new_obj" | head -40 | while read a rest; do a=${a%:}; echo "$a $(arm-linux-gnueabi-addr2line -e apkenv 0x$a)"; done

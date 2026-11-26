#include <unistd.h>
#include <fcntl.h>
#include <sys/syscall.h>
#include <stdio.h>
int main(int c, char **v) {
  for (int i = 1; i < c; i++) {
    int fd = syscall(SYS_openat, AT_FDCWD, v[i], O_RDONLY);
    char b[80] = {0}; int n = fd >= 0 ? read(fd, b, 79) : -1;
    for (int j = 0; j < n; j++) if (b[j] == '\n') { b[j] = 0; break; }
    printf("%s: fd=%d %s\n", v[i], fd, n > 0 ? b : "");
  }
  return 0;
}

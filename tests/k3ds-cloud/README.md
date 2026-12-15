# K3DS Cloud preview
Run the standalone backup engine regression test from the repository root using JDK 17:
```sh
mkdir -p /tmp/k3ds-cloud-test
javac -d /tmp/k3ds-cloud-test src/android/app/src/main/java/org/citra/citra_emu/utils/K3dsBackup.java tests/k3ds-cloud/K3dsBackupTest.java
java -cp /tmp/k3ds-cloud-test K3dsBackupTest
```
On Android: Settings > K3DS Cloud > Create backup. Select Downloads or a document provider such as Google Drive if available. Confirm upload in Drive. Change a harmless setting, restore the archive, close and reopen K3DS. Confirm in-game save and setting recovery. Test invalid ZIP before valuable save data. Recovery folders retain previous data; do not delete until verification. This preview does not include sysdata keys, separate ROMs, caching, encryption or automatic sync. Installed SD/NAND content can make the ZIP large; keep private. A force stop during directory swaps can require manual recovery from K3DS-recovery-*.

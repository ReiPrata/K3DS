import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.zip.*;
import org.citra.citra_emu.utils.K3dsBackup;

public class K3dsBackupTest {
    static class Prefs implements K3dsBackup.Preferences {
        byte[] value = "{}".getBytes();
        public byte[] snapshot() { return value; }
        public void validate(byte[] data) throws IOException {
            if (!new String(data).startsWith("{")) throw new IOException("bad settings");
        }
        public void restore(byte[] data) { value = data; }
    }
    static void check(boolean value) { if (!value) throw new AssertionError(); }
    public static void main(String[] args) throws Exception {
        Path base=Files.createTempDirectory("k3ds-test");
        Path root=Files.createDirectory(base.resolve("data"));
        Files.createDirectories(root.resolve("sdmc/saves"));
        Files.writeString(root.resolve("sdmc/saves/save.bin"),"original");
        Files.createDirectories(root.resolve("config"));
        Files.writeString(root.resolve("config/config.ini"),"config");
        Files.createDirectories(root.resolve("states"));
        Files.writeString(root.resolve("states/test"),"state");
        Files.createDirectories(root.resolve("roms"));
        Files.writeString(root.resolve("roms/game.3ds"),"rom");
        Prefs p=new Prefs();
        ByteArrayOutputStream archive=new ByteArrayOutputStream();
        K3dsBackup.exportBackup(root.toFile(),archive,p.snapshot());
        Files.writeString(root.resolve("sdmc/saves/save.bin"),"new");
        Files.writeString(root.resolve("sdmc/saves/other.bin"),"other");
        p.value="{new}".getBytes();
        File previous=K3dsBackup.restoreBackup(root.toFile(),new ByteArrayInputStream(archive.toByteArray()),p);
        check(Files.readString(root.resolve("sdmc/saves/save.bin")).equals("original"));
        check(Files.readString(previous.toPath().resolve("sdmc/saves/save.bin")).equals("new"));
        check(!Files.exists(root.resolve("sdmc/saves/other.bin")));
        check(Files.readString(root.resolve("roms/game.3ds")).equals("rom"));
        check(new String(p.value).equals("{}"));
        for (byte[] invalid : new byte[][]{Arrays.copyOf(archive.toByteArray(),50), malicious()}) {
            try {
                K3dsBackup.restoreBackup(root.toFile(),new ByteArrayInputStream(invalid),p);
                throw new AssertionError("invalid restore succeeded");
            } catch(IOException expected) {}
            check(Files.readString(root.resolve("sdmc/saves/save.bin")).equals("original"));
            check(!Files.exists(root.resolve("evil")));
        }
        System.out.println("PASS: backup, restore, safety copy, ROM exclusion, truncation, path traversal");
    }
    static byte[] malicious() throws Exception {
        ByteArrayOutputStream out=new ByteArrayOutputStream();
        try(ZipOutputStream z=new ZipOutputStream(out)) {
            for(String[] row:new String[][]{{"k3ds-backup-v1","K3DS 1\n"},{"android-settings.json","{}"},{"config/",""},{"config/../evil","bad"}}) {
                z.putNextEntry(new ZipEntry(row[0])); z.write(row[1].getBytes()); z.closeEntry();
            }
        }
        return out.toByteArray();
    }
}

import android.util.Base64;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.KeyStore;
import java.util.Arrays;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/**
 * Copies the history out of an installed debug build of Revela whose signing
 * key is gone, so a newer build can restore it. Only reads: nothing in the
 * installed app is changed.
 *
 * Runs on the phone as that app (adb shell run-as), because the database
 * password is locked to it. Writes a zip to stdout; progress goes to stderr.
 *
 * Build: javac --release 8 against android.jar, then d8 --min-api 28. With
 * classes.dex on the phone as /data/local/tmp/revela-rescue.dex:
 *
 *   adb shell chmod 444 /data/local/tmp/revela-rescue.dex
 *   adb shell "run-as com.revela.app sh -c 'CLASSPATH=/data/local/tmp/revela-rescue.dex exec app_process
 *     /system/bin Rescue /data/user/0/com.revela.app' | cat > /sdcard/Download/revela-history.zip"
 *
 * Android aborts on a dex file others may write to, hence chmod; and the app
 * may not write to Downloads itself, hence the pipe.
 */
public class Rescue {

    public static void main(String[] args) {
        try {
            run(new File(args[0]));
        } catch (Throwable t) {
            System.err.println("RESCUE FAILED: " + t);
            t.printStackTrace();
            System.exit(1);
        }
        System.exit(0); // binder threads would keep the process alive
    }

    private static void run(File app) throws Exception {
        File db = new File(app, "databases/revela.db");
        if (!db.isFile()) throw new IllegalStateException("No Revela database at " + db);

        byte[] passphrase = unwrap(preference(new File(app, "shared_prefs/revela_db.xml"),
                "<string name=\"wrapped_passphrase\">([^<]+)</string>"));
        System.err.println("Password unlocked.");

        ZipOutputStream zip = new ZipOutputStream(System.out);
        zip.setLevel(1); // encrypted data does not compress
        StringBuilder hex = new StringBuilder();
        for (byte b : passphrase) hex.append(String.format("%02x", b));
        put(zip, "passphrase", hex.toString());
        put(zip, "observation_start", preference(new File(app, "shared_prefs/revela_prefs.xml"),
                "name=\"observation_start\" value=\"(\\d+)\""));
        copy(zip, db);
        File wal = new File(db.getPath() + "-wal");
        if (wal.isFile() && wal.length() > 0) copy(zip, wal);
        put(zip, "complete", "1"); // last, so a cut-off file is recognisable
        zip.finish();
        System.out.flush();
        if (System.out.checkError()) throw new IllegalStateException("Could not write the file (is the phone full?)");
        System.err.println("RESCUE OK: " + (db.length() + wal.length()) / 1024 + " KB of history copied.");
    }

    private static String preference(File file, String pattern) throws Exception {
        String xml = new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
        Matcher m = Pattern.compile(pattern).matcher(xml);
        if (!m.find()) throw new IllegalStateException("Expected value missing in " + file.getName());
        return m.group(1).replace("&#10;", "").trim();
    }

    /** Mirrors DbKeyManager.unwrap; never creates a key. */
    private static byte[] unwrap(String stored) throws Exception {
        installKeystoreProvider();
        KeyStore keyStore = KeyStore.getInstance("AndroidKeyStore");
        keyStore.load(null);
        SecretKey key = (SecretKey) keyStore.getKey("revela_db_key", null);
        if (key == null) throw new IllegalStateException("The database key is not accessible");
        byte[] payload = Base64.decode(stored, Base64.NO_WRAP);
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(128, Arrays.copyOf(payload, 12)));
        return cipher.doFinal(payload, 12, payload.length - 12); // fails if anything is off
    }

    /** Apps get this from the system at startup; a bare process has to ask. */
    private static void installKeystoreProvider() throws Exception {
        String[] names = {
            "android.security.keystore2.AndroidKeyStoreProvider", // Android 12+
            "android.security.keystore.AndroidKeyStoreProvider",
        };
        for (String name : names) {
            try {
                Class.forName(name).getMethod("install").invoke(null);
                return;
            } catch (ClassNotFoundException next) {
                // older Android
            }
        }
        throw new IllegalStateException("No Android keystore on this phone");
    }

    private static void put(ZipOutputStream zip, String name, String text) throws Exception {
        zip.putNextEntry(new ZipEntry(name));
        zip.write(text.getBytes(StandardCharsets.UTF_8));
        zip.closeEntry();
    }

    private static void copy(ZipOutputStream zip, File file) throws Exception {
        zip.putNextEntry(new ZipEntry(file.getName()));
        try (InputStream in = new FileInputStream(file)) {
            byte[] buffer = new byte[1 << 16];
            for (int n; (n = in.read(buffer)) > 0; ) zip.write(buffer, 0, n);
        }
        zip.closeEntry();
    }
}

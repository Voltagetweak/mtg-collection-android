package com.voltagetweak.mtgcollection;
import android.app.Activity;
import android.hardware.biometrics.BiometricManager;
import android.hardware.biometrics.BiometricPrompt;
import android.os.CancellationSignal;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import java.io.*;
import java.security.KeyStore;
import java.nio.charset.StandardCharsets;
import javax.crypto.*;
import javax.crypto.spec.GCMParameterSpec;

/** Explicitly opt-in encrypted snapshot, no tokens. Requires a strong biometric each use. */
final class OfflineVault {
    private static final String ALIAS="mtg.offline.snapshot.v1";
    private final Activity activity;
    private final File file;
    interface Result { void success(String text); void fail(String message); }
    OfflineVault(Activity a){activity=a;file=new File(a.getFilesDir(),"collection-vault.bin");}
    boolean exists(){return file.isFile();}
    void delete(){file.delete();try{KeyStore ks=KeyStore.getInstance("AndroidKeyStore");ks.load(null);ks.deleteEntry(ALIAS);}catch(Exception ignored){}}
    private SecretKey key(boolean create)throws Exception{KeyStore ks=KeyStore.getInstance("AndroidKeyStore");ks.load(null);if(ks.containsAlias(ALIAS))return (SecretKey)ks.getKey(ALIAS,null);if(!create)throw new IOException("Offline key unavailable; sign in and save a new copy");KeyGenerator g=KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES,"AndroidKeyStore");g.init(new KeyGenParameterSpec.Builder(ALIAS,KeyProperties.PURPOSE_ENCRYPT|KeyProperties.PURPOSE_DECRYPT).setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).setKeySize(256).setUserAuthenticationRequired(true).setUserAuthenticationParameters(0,KeyProperties.AUTH_BIOMETRIC_STRONG).setInvalidatedByBiometricEnrollment(true).build());return g.generateKey();}
    private void prompt(String title,Cipher cipher,Result r,Work work){BiometricManager manager=activity.getSystemService(BiometricManager.class);if(manager.canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG)!=BiometricManager.BIOMETRIC_SUCCESS){r.fail("Set up a supported strong biometric in Android settings first.");return;}new BiometricPrompt.Builder(activity).setTitle(title).setSubtitle("MTG offline collection").setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG).setNegativeButton("Cancel",activity.getMainExecutor(),(d,w)->r.fail("Cancelled")).build().authenticate(new BiometricPrompt.CryptoObject(cipher),new CancellationSignal(),activity.getMainExecutor(),new BiometricPrompt.AuthenticationCallback(){@Override public void onAuthenticationSucceeded(BiometricPrompt.AuthenticationResult result){try{r.success(work.run(result.getCryptoObject().getCipher()));}catch(Exception e){r.fail("Offline vault unavailable. Sign in online and save a fresh copy.");}}@Override public void onAuthenticationError(int code,CharSequence message){r.fail(message.toString());}});}
    interface Work{String run(Cipher c)throws Exception;}
    void save(String text,Result r){try{Cipher c=Cipher.getInstance("AES/GCM/NoPadding");c.init(Cipher.ENCRYPT_MODE,key(true));prompt("Save encrypted offline copy",c,r,verified->{byte[] data=verified.doFinal(text.getBytes(StandardCharsets.UTF_8));byte[] iv=verified.getIV();android.util.AtomicFile atomic=new android.util.AtomicFile(file);FileOutputStream out=atomic.startWrite();try{out.write(iv.length);out.write(iv);out.write(data);atomic.finishWrite(out);}catch(Exception e){atomic.failWrite(out);throw e;}return "Offline copy saved";});}catch(Exception e){r.fail("Unable to create vault. Check biometric settings; if they changed, delete the old offline copy first.");}}
    void open(Result r){try{byte[] all;try(FileInputStream in=new FileInputStream(file)){if(file.length()>8_000_000||file.length()<29)throw new IOException("Invalid vault");ByteArrayOutputStream out=new ByteArrayOutputStream();byte[] buf=new byte[8192];int count;while((count=in.read(buf))!=-1){if(out.size()+count>8_000_000)throw new IOException("Vault too large");out.write(buf,0,count);}all=out.toByteArray();}int n=all[0]&255;if(n!=12||all.length<=n+16)throw new IOException("Invalid vault");Cipher c=Cipher.getInstance("AES/GCM/NoPadding");c.init(Cipher.DECRYPT_MODE,key(false),new GCMParameterSpec(128,all,1,n));prompt("Unlock offline collection",c,r,verified->new String(verified.doFinal(all,1+n,all.length-1-n),StandardCharsets.UTF_8));}catch(Exception e){r.fail("Offline copy unavailable. Sign in online and save a new copy.");}}
}

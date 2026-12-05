package com.voltagetweak.mtgcollection;

import android.app.Activity;
import android.content.Context;
import android.hardware.biometrics.BiometricManager;
import android.hardware.biometrics.BiometricPrompt;
import android.os.CancellationSignal;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.AtomicFile;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.security.spec.MGF1ParameterSpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.crypto.*;
import javax.crypto.spec.*;

/** Device-local refresh token, encrypted using a biometric-gated private key.
 * Public-key wrapping permits atomic rotation without a prompt during an unlocked session.
 * No password, TOTP seed, or access token is saved. */
final class SessionVault {
    private static final String ALIAS="mtg.session.biometric.v1";
    private static final String RSA="RSA/ECB/OAEPWithSHA-256AndMGF1Padding";
    private static final OAEPParameterSpec OAEP=new OAEPParameterSpec("SHA-256","MGF1",MGF1ParameterSpec.SHA1,PSource.PSpecified.DEFAULT);
    private static final int MAX=16384;
    private static final byte[] AAD="mtg.session.v1".getBytes(StandardCharsets.UTF_8);
    private final AtomicFile file;
    SessionVault(Context context){file=new AtomicFile(new File(context.getNoBackupFilesDir(),"mtg-session.bin"));}
    interface Result {void success(String token);void fail(String message);}
    private KeyStore keys()throws Exception{KeyStore ks=KeyStore.getInstance("AndroidKeyStore");ks.load(null);return ks;}
    boolean exists(){return file.getBaseFile().isFile()||new File(file.getBaseFile().getPath()+".bak").isFile();}
    synchronized void delete(){file.delete();try{keys().deleteEntry(ALIAS);}catch(Exception ignored){}}
    synchronized byte[] prepare(String token)throws Exception{
        delete();
        KeyPairGenerator g=KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_RSA,"AndroidKeyStore");
        g.initialize(new KeyGenParameterSpec.Builder(ALIAS,KeyProperties.PURPOSE_DECRYPT)
            .setKeySize(2048).setDigests(KeyProperties.DIGEST_SHA256,KeyProperties.DIGEST_SHA1)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_RSA_OAEP)
            .setUserAuthenticationRequired(true)
            .setUserAuthenticationParameters(0,KeyProperties.AUTH_BIOMETRIC_STRONG)
            .setInvalidatedByBiometricEnrollment(true).build());
        g.generateKeyPair();
        return seal(token);
    }
    private byte[] seal(String token)throws Exception{
        byte[] plain=token.getBytes(StandardCharsets.UTF_8);
        if(plain.length==0||plain.length>8192)throw new IOException("Invalid session size");
        byte[] secret=new byte[32];new SecureRandom().nextBytes(secret);
        try{
            PublicKey p=keys().getCertificate(ALIAS).getPublicKey();
            p=KeyFactory.getInstance("RSA").generatePublic(new X509EncodedKeySpec(p.getEncoded()));
            Cipher rsa=Cipher.getInstance(RSA);rsa.init(Cipher.ENCRYPT_MODE,p,OAEP);
            byte[] wrapped=rsa.doFinal(secret);
            Cipher aes=Cipher.getInstance("AES/GCM/NoPadding");aes.init(Cipher.ENCRYPT_MODE,new SecretKeySpec(secret,"AES"));aes.updateAAD(AAD);
            byte[] encrypted=aes.doFinal(plain),iv=aes.getIV();
            if(wrapped.length!=256||iv.length!=12)throw new IOException("Invalid encryption parameters");
            ByteArrayOutputStream out=new ByteArrayOutputStream();out.write(1);out.write(wrapped);out.write(iv);out.write(encrypted);return out.toByteArray();
        }finally{Arrays.fill(secret,(byte)0);Arrays.fill(plain,(byte)0);}
    }
    synchronized void save(String token)throws Exception{byte[] sealed=seal(token);FileOutputStream out=file.startWrite();try{out.write(sealed);file.finishWrite(out);}catch(Exception e){file.failWrite(out);throw e;}}
    synchronized byte[] read()throws Exception{try(InputStream in=file.openRead();ByteArrayOutputStream out=new ByteArrayOutputStream()){byte[] buf=new byte[4096];int n;while((n=in.read(buf))!=-1){if(out.size()+n>MAX)throw new IOException("Invalid session file");out.write(buf,0,n);}return out.toByteArray();}}
    CancellationSignal unlock(Activity activity,byte[] sealed,Result result){
        CancellationSignal cancel=new CancellationSignal();
        AtomicBoolean completed=new AtomicBoolean();
        try{
            if(sealed.length<286||sealed.length>MAX||sealed[0]!=1)throw new IOException("Invalid session file");
            BiometricManager manager=activity.getSystemService(BiometricManager.class);
            if(manager.canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG)!=BiometricManager.BIOMETRIC_SUCCESS)throw new IOException("Set up a strong biometric in Android settings first.");
            PrivateKey privateKey=(PrivateKey)keys().getKey(ALIAS,null);
            if(privateKey==null)throw new IOException("Fingerprint key unavailable. Use full login.");
            Cipher rsa=Cipher.getInstance(RSA);rsa.init(Cipher.DECRYPT_MODE,privateKey,OAEP);
            new BiometricPrompt.Builder(activity).setTitle("Unlock MTG Collection Manager")
                .setSubtitle("Use your enrolled biometric to unlock your saved session")
                .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG)
                .setNegativeButton("Use full login",activity.getMainExecutor(),(d,w)->{if(completed.compareAndSet(false,true))result.fail("Cancelled.");})
                .build().authenticate(new BiometricPrompt.CryptoObject(rsa),cancel,activity.getMainExecutor(),new BiometricPrompt.AuthenticationCallback(){
                    @Override public void onAuthenticationSucceeded(BiometricPrompt.AuthenticationResult r){
                        if(!completed.compareAndSet(false,true))return;
                        String token;byte[] secret=null,plain=null;
                        try{
                            secret=r.getCryptoObject().getCipher().doFinal(sealed,1,256);
                            Cipher aes=Cipher.getInstance("AES/GCM/NoPadding");
                            aes.init(Cipher.DECRYPT_MODE,new SecretKeySpec(secret,"AES"),new GCMParameterSpec(128,sealed,257,12));aes.updateAAD(AAD);
                            plain=aes.doFinal(sealed,269,sealed.length-269);token=new String(plain,StandardCharsets.UTF_8);
                        }catch(Exception e){result.fail("Saved session cannot be unlocked. Use full login.");return;}
                        finally{if(secret!=null)Arrays.fill(secret,(byte)0);if(plain!=null)Arrays.fill(plain,(byte)0);}
                        result.success(token);
                    }
                    @Override public void onAuthenticationError(int code,CharSequence message){if(completed.compareAndSet(false,true))result.fail(message.toString());}
                });
        }catch(Exception e){if(completed.compareAndSet(false,true))result.fail("Fingerprint login unavailable. Use full login or check Android biometric settings.");}
        return cancel;
    }
}

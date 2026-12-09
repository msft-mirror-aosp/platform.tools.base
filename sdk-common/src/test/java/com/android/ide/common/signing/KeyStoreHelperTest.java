/*
 * Copyright (C) 2011 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.android.ide.common.signing;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import com.android.annotations.NonNull;
import com.android.annotations.Nullable;
import com.android.utils.ILogger;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.security.KeyStore;
import java.security.PrivateKey;
import java.security.cert.X509Certificate;
import java.security.interfaces.RSAPublicKey;
import java.util.Arrays;
import java.util.Calendar;
import java.util.Collections;
import junit.framework.Assert;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class KeyStoreHelperTest {

    @Rule
    public TemporaryFolder mTemporaryFolder = new TemporaryFolder();

    @Test
    public void testCreateAndCheckKey() throws Exception {
        File tempFolder = mTemporaryFolder.newFolder();
        File keystoreFile = new File(tempFolder, "debug.keystore");
        keystoreFile.deleteOnExit();

        // b/185013369: Make sure the password can start with a '-' and have special characters
        String storePass = "-V8<Q:j|YiP/f+'0VP]a~Z8LG storePass \"!#";
        String keyPass = "-V8<Q:j|YiP/f+'0VP]a~Z8LG \"quote\" keyPass";
        String keyAlias = "AndroidDebugKey";

        FakeLogger fakeLogger = new FakeLogger();

        // "now" is just slightly before the key was created
        long now = System.currentTimeMillis();

        // create the keystore
        KeystoreHelper.createDebugStore(
                null, keystoreFile, storePass, keyPass, keyAlias, fakeLogger);

        // read the key back
        CertificateInfo certificateInfo =
                KeystoreHelper.getCertificateInfo(null, keystoreFile, storePass, keyPass, keyAlias);

        assertNotNull(certificateInfo);

        assertEquals("", fakeLogger.getErr());

        PrivateKey key = certificateInfo.getKey();
        assertNotNull(key);

        X509Certificate certificate = certificateInfo.getCertificate();
        assertNotNull(certificate);

        // The "not-after" (a.k.a. expiration) date should be after "now"
        Calendar c = Calendar.getInstance();
        c.setTimeInMillis(now);
        assertTrue(certificate.getNotAfter().compareTo(c.getTime()) > 0);

        // It should be valid after 1 year from now (adjust by a second since the 'now' time
        // doesn't exactly match the creation time... 1 second should be enough.)
        c.add(Calendar.DAY_OF_YEAR, 365);
        c.add(Calendar.SECOND, -1);
        assertTrue("1 year expiration failed",
                certificate.getNotAfter().compareTo(c.getTime()) > 0);

        // and 30 years from now
        c.add(Calendar.DAY_OF_YEAR, 29 * 365);
        // remove 1 hour to handle for PST/PDT issue
        c.add(Calendar.HOUR_OF_DAY, -1);
        assertTrue("30 year expiration failed",
                certificate.getNotAfter().compareTo(c.getTime()) > 0);

        // however expiration date should be passed in 30 years + a few hours
        c.add(Calendar.HOUR, 5);
        assertFalse("30 year and few hours expiration failed",
                certificate.getNotAfter().compareTo(c.getTime()) > 0);
    }

    @Test
    public void testAppendNewKeyToExistingKeyStore() throws Exception {
        File tempFolder = mTemporaryFolder.newFolder();
        File keystoreFile = new File(tempFolder, "debug.keystore");
        keystoreFile.deleteOnExit();

        // b/185013369: Make sure the password can start with a '-' and have special characters
        String storePass = "-V8<Q:j|YiP/f+'0VP]a~Z8LG storePass \"!#";
        String keyPass = "-V8<Q:j|YiP/f+'0VP]a~Z8LG \"quote\" keyPass";
        String keyAlias1 = "AndroidDebugKey1";
        String keyAlias2 = "AndroidDebugKey2";

        FakeLogger fakeLogger = new FakeLogger();

        // create the keystore
        KeystoreHelper.createDebugStore(
                null, keystoreFile, storePass, keyPass, keyAlias1, fakeLogger);
        // Add one more alias
        KeystoreHelper.createDebugStore(
                null, keystoreFile, storePass, keyPass, keyAlias2, fakeLogger);

        InputStream is = new FileInputStream(keystoreFile);
        final KeyStore keyStore = KeyStore.getInstance(KeyStore.getDefaultType());
        keyStore.load(is, storePass.toCharArray());

        // Keys are actually lower-cased
        Assert.assertEquals(
                Arrays.asList(keyAlias1.toLowerCase(), keyAlias2.toLowerCase()),
                Collections.list(keyStore.aliases()));
    }

    @Test
    public void testAppendNewKeyWithWrongPassword() throws Exception {
        File tempFolder = mTemporaryFolder.newFolder();
        File keystoreFile = new File(tempFolder, "debug.keystore");
        keystoreFile.deleteOnExit();

        // b/185013369: Make sure the password can start with a '-' and have special characters
        String storePass = "-V8<Q:j|YiP/f+'0VP]a~Z8LG storePass \"!#";
        String keyPass = "-V8<Q:j|YiP/f+'0VP]a~Z8LG \"quote\" keyPass";
        String keyAlias1 = "AndroidDebugKey1";
        String keyAlias2 = "AndroidDebugKey2";

        FakeLogger fakeLogger = new FakeLogger();

        // create the keystore
        KeystoreHelper.createDebugStore(
                null, keystoreFile, storePass, keyPass, keyAlias1, fakeLogger);

        try {
            // Add one more alias using wrong keystore password
            KeystoreHelper.createDebugStore(
                    null, keystoreFile, "wrong", keyPass, keyAlias2, fakeLogger);
            Assert.fail("Should not reach here, exception should be thrown.");
        } catch (KeytoolException e) {
            Assert.assertEquals(
                    "Failed to load keystore: keystore password was incorrect", e.getMessage());
        }
    }

    @Test
    public void testCreateNewStoreDefaultsToRsa4096WithSha512() throws Exception {
        File tempFolder = mTemporaryFolder.newFolder();
        File keystoreFile = new File(tempFolder, "release.jks");

        KeystoreHelper.createNewStore(
                null,
                keystoreFile,
                "storePass",
                "keyPass",
                "releaseKey",
                "CN=Release Test",
                25);

        CertificateInfo info =
                KeystoreHelper.getCertificateInfo(
                        null, keystoreFile, "storePass", "keyPass", "releaseKey");
        X509Certificate cert = info.getCertificate();
        assertEquals("RSA", cert.getPublicKey().getAlgorithm());
        assertEquals(
                KeystoreHelper.DEFAULT_KEY_SIZE,
                ((RSAPublicKey) cert.getPublicKey()).getModulus().bitLength());
        assertEquals("SHA512withRSA", cert.getSigAlgName());
        assertTrue(SigningKeyValidator.validate(info).isStrong());
    }

    @Test
    public void testCreateDebugStoreUsesRsa2048WithSha256() throws Exception {
        File tempFolder = mTemporaryFolder.newFolder();
        File keystoreFile = new File(tempFolder, "debug.keystore");

        KeystoreHelper.createDebugStore(
                null, keystoreFile, "android", "android", "AndroidDebugKey", new FakeLogger());

        CertificateInfo info =
                KeystoreHelper.getCertificateInfo(
                        null, keystoreFile, "android", "android", "AndroidDebugKey");
        X509Certificate cert = info.getCertificate();
        assertEquals("RSA", cert.getPublicKey().getAlgorithm());
        assertEquals(
                KeystoreHelper.DEFAULT_DEBUG_KEY_SIZE,
                ((RSAPublicKey) cert.getPublicKey()).getModulus().bitLength());
        assertEquals("SHA256withRSA", cert.getSigAlgName());
        assertTrue(SigningKeyValidator.validate(info).isStrong());
    }

    @Test
    public void testCreateNewStoreExplicitKeySizesSelectExpectedSignatureAlgorithm()
            throws Exception {
        File tempFolder = mTemporaryFolder.newFolder();

        File ks2048 = new File(tempFolder, "ks2048.jks");
        KeystoreHelper.createNewStore(
                null, ks2048, "storePass", "keyPass", "key2048", "CN=Test 2048", 25, 2048);
        X509Certificate cert2048 =
                KeystoreHelper.getCertificateInfo(
                                null, ks2048, "storePass", "keyPass", "key2048")
                        .getCertificate();
        assertEquals(2048, ((RSAPublicKey) cert2048.getPublicKey()).getModulus().bitLength());
        assertEquals("SHA256withRSA", cert2048.getSigAlgName());

        File ks3072 = new File(tempFolder, "ks3072.jks");
        KeystoreHelper.createNewStore(
                null, ks3072, "storePass", "keyPass", "key3072", "CN=Test 3072", 25, 3072);
        X509Certificate cert3072 =
                KeystoreHelper.getCertificateInfo(
                                null, ks3072, "storePass", "keyPass", "key3072")
                        .getCertificate();
        assertEquals(3072, ((RSAPublicKey) cert3072.getPublicKey()).getModulus().bitLength());
        assertEquals("SHA256withRSA", cert3072.getSigAlgName());
    }

    private static class FakeLogger implements ILogger {
        private String mOut = "";
        private String mErr = "";

        public String getOut() {
            return mOut;
        }

        public String getErr() {
            return mErr;
        }

        @Override
        public void error(@Nullable Throwable t, @Nullable String msgFormat, Object... args) {
            String message = msgFormat != null ?
                    String.format(msgFormat, args) :
                    t != null ? t.getClass().getCanonicalName() : "ERROR!";
            mErr += message + "\n";
        }

        @Override
        public void warning(@NonNull String msgFormat, Object... args) {
            String message = String.format(msgFormat, args);
            mOut += message + "\n";
        }

        @Override
        public void info(@NonNull String msgFormat, Object... args) {
            String message = String.format(msgFormat, args);
            mOut += message + "\n";
        }

        @Override
        public void verbose(@NonNull String msgFormat, Object... args) {
            String message = String.format(msgFormat, args);
            mOut += message + "\n";
        }
    }
}

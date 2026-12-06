# Third-party software and data

Voice Call application code is licensed under GNU GPL v3 only. The components below retain their upstream licenses.

| Component | Version | License and source |
| --- | --- | --- |
| Vosk Android | 0.3.75 | Apache-2.0. [Source repository](https://github.com/alphacep/vosk-api), [published artifacts and Java source archive](https://repo.maven.apache.org/maven2/com/alphacephei/vosk-android/0.3.75/), [native Android build recipe](https://github.com/alphacep/vosk-api/blob/master/android/lib/build-vosk.sh). |
| Vosk Russian and English models | small-ru-0.22, small-en-us-0.15 | Apache-2.0 per the [Vosk model catalog](https://alphacephei.com/vosk/models). The original archives and their README files are preserved. |
| Java Native Access (JNA) | 5.18.1 | Used under Apache-2.0, one of JNA's upstream license options. [Source](https://github.com/java-native-access/jna/tree/5.18.1). |
| libffi bundled with JNA | JNA 5.18.1 | MIT. [License and attribution](libffi.txt) · [Bundled source](https://github.com/java-native-access/jna/tree/5.18.1/native/libffi). |
| libf2c bundled through CLAPACK | CLAPACK 3.2.1 in the Vosk build recipe | [Copyright and permission notice](libf2c.txt) · [Source](https://github.com/alphacep/clapack/tree/v3.2.1/F2CLIBS/libf2c). |
| Zstandard and Zstd JNI | 1.5.7 / 1.5.7-12 | Zstandard is used under BSD-3-Clause and the JNI bindings under BSD-2-Clause. [Source and license files](https://github.com/luben/zstd-jni/tree/v1.5.7-12). |
| xxHash bundled with Zstandard | Zstandard 1.5.7 | Used under the BSD license option from Zstandard. [Copyright and source](xxHash.txt) · [License](Zstandard.txt). |

The Vosk AAR is the upstream Maven Central binary. Its Android build recipe references [Kaldi](https://github.com/alphacep/kaldi/tree/vosk-android), [OpenFst](https://github.com/alphacep/openfst), [OpenBLAS](https://github.com/OpenMathLib/OpenBLAS/tree/v0.3.20) and [CLAPACK](https://github.com/alphacep/clapack/tree/v3.2.1). The precise native source revisions and any patches used for this AAR are still unverified. [Upstream request for the source and build manifest](https://github.com/alphacep/vosk-api/issues/2072).

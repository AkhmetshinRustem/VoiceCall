// SPDX-License-Identifier: GPL-3.0-only
import com.github.luben.zstd.ZstdOutputStream;
import java.io.BufferedOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

class PackVoiceAsset {
    public static void main(String[] args) throws Exception {
        Path source = Path.of(args[0]);
        Path destination = Path.of(args[1]);
        try (var input = new ZipFile(source.toFile());
             var file = new BufferedOutputStream(Files.newOutputStream(destination));
             var compressed = new ZstdOutputStream(file, 16);
             var output = new ZipOutputStream(compressed)) {
            compressed.setChecksum(true);
            var entries = input.entries();
            while (entries.hasMoreElements()) {
                ZipEntry original = entries.nextElement();
                if (original.isDirectory()) continue;
                ZipEntry member = new ZipEntry(original.getName());
                member.setMethod(ZipEntry.STORED);
                member.setSize(original.getSize());
                member.setCompressedSize(original.getSize());
                member.setCrc(original.getCrc());
                member.setTime(0);
                output.putNextEntry(member);
                try (var bytes = input.getInputStream(original)) {
                    bytes.transferTo(output);
                }
                output.closeEntry();
            }
        }
    }
}

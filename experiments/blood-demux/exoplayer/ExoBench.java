import androidx.media3.common.*;
import androidx.media3.common.util.ParsableByteArray;
import androidx.media3.extractor.*;
import androidx.media3.extractor.mkv.MatroskaExtractor;
import androidx.media3.extractor.mp4.Mp4Extractor;
import androidx.media3.extractor.text.SubtitleParser;
import java.io.*; import java.nio.file.*; import java.util.*;

/** Drives Media3's real extractors from memory: container parsing plus the copy into sample buffers. */
public class ExoBench {
  static final class Track implements TrackOutput {
    // Same 64 KiB segment size as Media3's DefaultAllocator, recycled like a drained SampleQueue.
    final byte[][] segs = new byte[256][65536]; long pos;
    int hash; static boolean verify;
    void h(byte[] b, int o, int n) { for (int i = o; i < o + n; i++) hash = hash * 31 + (b[i] & 255); }
    long samples, keys, bytes, lastPts; Format format;
    public void format(Format f) { format = f; }
    public int sampleData(DataReader in, int len, boolean allowEnd, int part) throws IOException {
      int off = (int) (pos & 65535);
      int n = in.read(segs[(int) (pos >>> 16) & 255], off, Math.min(len, 65536 - off));
      if (n == C.RESULT_END_OF_INPUT) { if (allowEnd) return n; throw new EOFException(); }
      if (verify) h(segs[(int) (pos >>> 16) & 255], off, n); pos += n; return n;
    }
    public void sampleData(ParsableByteArray d, int len, int part) {
      while (len > 0) { int off = (int) (pos & 65535), n = Math.min(len, 65536 - off);
        d.readBytes(segs[(int) (pos >>> 16) & 255], off, n); if (verify) h(segs[(int) (pos >>> 16) & 255], off, n); pos += n; len -= n; }
    }
    public void sampleMetadata(long t, int flags, int size, int offset, CryptoData c) {
      samples++; bytes += size; lastPts = t; if ((flags & C.BUFFER_FLAG_KEY_FRAME) != 0) keys++;
    }
  }
  static final class Out implements ExtractorOutput {
    final Map<Integer, Track> tracks = new LinkedHashMap<>(); SeekMap seekMap;
    public TrackOutput track(int id, int type) { return tracks.computeIfAbsent(id, k -> new Track()); }
    public void endTracks() {} public void seekMap(SeekMap m) { seekMap = m; }
  }
  static final class Mem implements DataReader {
    final byte[] b; int p; Mem(byte[] b, int p) { this.b = b; this.p = p; }
    public int read(byte[] d, int o, int n) { if (n == 0) return 0; if (p >= b.length) return C.RESULT_END_OF_INPUT;
      n = Math.min(n, b.length - p); System.arraycopy(b, p, d, o, n); p += n; return n; }
  }
  static Out run(byte[] file, boolean mkv) throws Exception {
    Extractor ex = mkv ? new MatroskaExtractor(SubtitleParser.Factory.UNSUPPORTED) : new Mp4Extractor(SubtitleParser.Factory.UNSUPPORTED);
    Out out = new Out(); ex.init(out); PositionHolder ph = new PositionHolder();
    DefaultExtractorInput in = new DefaultExtractorInput(new Mem(file, 0), 0, file.length);
    while (true) { int r = ex.read(in, ph);
      if (r == Extractor.RESULT_END_OF_INPUT) break;
      if (r == Extractor.RESULT_SEEK) in = new DefaultExtractorInput(new Mem(file, (int) ph.position), ph.position, file.length); }
    ex.release(); return out;
  }
  public static void main(String[] a) throws Exception {
    byte[] file = Files.readAllBytes(Path.of(a[0])); boolean mkv = a[0].endsWith(".mkv"); int runs = Integer.parseInt(a[1]);
    double[] ms = new double[runs]; Out o = null;
    for (int i = 0; i < runs; i++) { long t = System.nanoTime(); o = run(file, mkv); ms[i] = (System.nanoTime() - t) / 1e6; }
    double first = ms[0]; double[] warm = Arrays.copyOfRange(ms, Math.min(5, runs - 1), runs); Arrays.sort(warm);
    double med = warm[warm.length / 2];
    System.out.printf("%s first=%.1fms warm median=%.1fms min=%.1f max=%.1f  %.0f MB/s%n", a[0], first, med, warm[0], warm[warm.length-1], file.length / 1e3 / med);
    Track.verify = true; o = run(file, mkv);
    for (Track t : o.tracks.values()) System.out.printf("  %s samples=%d keys=%d bytes=%d lastPtsUs=%d hash=%s%n", t.format.sampleMimeType, t.samples, t.keys, t.bytes, t.lastPts, Integer.toUnsignedString(t.hash));
  }
}

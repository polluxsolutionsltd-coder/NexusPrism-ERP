package ke.nexusprism.erp.entities;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageReadParam;
import javax.imageio.ImageReader;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.ImageInputStream;
import javax.imageio.stream.ImageOutputStream;
import ke.nexusprism.erp.web.ApiException;
import org.springframework.http.HttpStatus;

/**
 * Turns an uploaded logo into a small JPEG on a white background. Small logos keep the
 * database rows and every generated PDF light, and JPEG bytes are embedded in a PDF as they
 * are, without decoding, which keeps PDF generation cheap on a small server.
 */
public final class LogoImages {

    /** Largest upload accepted, before normalising. */
    public static final int MAX_UPLOAD_BYTES = 5 * 1024 * 1024;
    static final int MAX_WIDTH = 900;
    static final int MAX_HEIGHT = 400;
    /** Refuse images whose pixel count could exhaust memory even when subsampled. */
    private static final long MAX_SOURCE_PIXELS = 40_000_000L;

    private LogoImages() {
    }

    /** Reads at most {@link #MAX_UPLOAD_BYTES} from the stream. */
    public static byte[] readUpload(InputStream in) throws IOException {
        byte[] data = in.readNBytes(MAX_UPLOAD_BYTES + 1);
        if (data.length > MAX_UPLOAD_BYTES) {
            throw new ApiException(HttpStatus.CONTENT_TOO_LARGE, "The logo must be 5 MB or smaller");
        }
        if (data.length == 0) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "The logo file is empty");
        }
        return data;
    }

    public static LegalEntityRepository.Logo normalise(byte[] upload) {
        try (ImageInputStream in = ImageIO.createImageInputStream(new ByteArrayInputStream(upload))) {
            var readers = in == null ? null : ImageIO.getImageReaders(in);
            if (readers == null || !readers.hasNext()) {
                throw unreadable();
            }
            ImageReader reader = readers.next();
            try {
                String format = reader.getFormatName().toLowerCase();
                if (!format.equals("png") && !format.equals("jpeg") && !format.equals("jpg") && !format.equals("gif")) {
                    throw new ApiException(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "Upload the logo as a PNG or JPEG image");
                }
                reader.setInput(in, true, true);
                int width = reader.getWidth(0);
                int height = reader.getHeight(0);
                if ((long) width * height > MAX_SOURCE_PIXELS) {
                    throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "The logo image is too large; use one under 6000 x 6000 pixels");
                }
                // Decode only every n-th pixel of a big image, so memory stays small.
                int step = Math.max(1, Math.min(width / (MAX_WIDTH * 2), height / (MAX_HEIGHT * 2)));
                ImageReadParam param = reader.getDefaultReadParam();
                param.setSourceSubsampling(step, step, 0, 0);
                BufferedImage source = reader.read(0, param);
                return encode(scale(source));
            } finally {
                reader.dispose();
            }
        } catch (IOException | RuntimeException e) {
            if (e instanceof ApiException api) {
                throw api;
            }
            throw unreadable();
        }
    }

    private static BufferedImage scale(BufferedImage source) {
        double ratio = Math.min(1.0, Math.min((double) MAX_WIDTH / source.getWidth(), (double) MAX_HEIGHT / source.getHeight()));
        int w = Math.max(1, (int) Math.round(source.getWidth() * ratio));
        int h = Math.max(1, (int) Math.round(source.getHeight() * ratio));
        BufferedImage out = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = out.createGraphics();
        try {
            g.setColor(Color.WHITE);
            g.fillRect(0, 0, w, h);
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
            g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
            g.drawImage(source, 0, 0, w, h, null);
        } finally {
            g.dispose();
        }
        return out;
    }

    private static LegalEntityRepository.Logo encode(BufferedImage image) throws IOException {
        ImageWriter writer = ImageIO.getImageWritersByFormatName("jpeg").next();
        var out = new ByteArrayOutputStream();
        try (ImageOutputStream ios = ImageIO.createImageOutputStream(out)) {
            writer.setOutput(ios);
            ImageWriteParam param = writer.getDefaultWriteParam();
            param.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
            param.setCompressionQuality(0.9f);
            writer.write(null, new IIOImage(image, null, null), param);
        } finally {
            writer.dispose();
        }
        return new LegalEntityRepository.Logo("image/jpeg", out.toByteArray(), image.getWidth(), image.getHeight(), null);
    }

    private static ApiException unreadable() {
        return new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "The file is not a readable PNG or JPEG image");
    }
}

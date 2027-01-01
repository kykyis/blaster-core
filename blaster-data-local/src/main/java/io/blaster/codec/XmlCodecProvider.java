package io.blaster.codec;

import java.io.ByteArrayInputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import javax.xml.XMLConstants;
import javax.xml.namespace.QName;
import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;

import io.blaster.spi.Codec;
import io.blaster.spi.CodecProvider;

/** UTF-8 XML containing one text value in a value element. */
public final class XmlCodecProvider implements CodecProvider {
    private static final int MAX_DEPTH = 1;
    private static final QName ROOT = new QName("value");
    private static final byte[] UTF8_BOM = "\uFEFF".getBytes(StandardCharsets.UTF_8);

    @Override
    public String id() {
        return "xml";
    }

    @Override
    public <T> Codec.Format<T> format(Class<T> type) {
        if (type != String.class) {
            throw new IllegalArgumentException("XML requires String");
        }

        // Verify all required protections during preflight, before opening a transport.
        secureFactory();
        return new Codec.Format<>(type, (value, output) -> write(String.class.cast(value), output),
                bytes -> type.cast(read(bytes)));
    }

    static void requireProperty(XMLInputFactory factory, String name, Object value) {
        factory.setProperty(name, value);

        if (!value.equals(factory.getProperty(name))) {
            throw new IllegalStateException("XML protection unavailable");
        }
    }

    private static XMLInputFactory secureFactory() {
        var factory = XMLInputFactory.newDefaultFactory();
        requireProperty(factory, "jdk.xml.dtd.support", "deny");
        requireProperty(factory, XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
        requireProperty(factory, XMLConstants.ACCESS_EXTERNAL_DTD, "");
        requireProperty(factory, "jdk.xml.maxElementDepth", Integer.toString(MAX_DEPTH));
        factory.setXMLResolver((publicId, systemId, baseUri, namespace) -> {
            throw new XMLStreamException("External access denied");
        });
        return factory;
    }

    private static String read(byte[] bytes) throws Exception {
        boolean hasBom = bytes.length >= UTF8_BOM.length
                && Arrays.equals(bytes, 0, UTF8_BOM.length, UTF8_BOM, 0, UTF8_BOM.length);
        int offset = hasBom ? UTF8_BOM.length : 0;
        var source = new ByteArrayInputStream(bytes, offset, bytes.length - offset);
        try (var input = new InputStreamReader(source, StandardCharsets.UTF_8.newDecoder())) {
            var reader = secureFactory().createXMLStreamReader(input);
            try {
                var version = reader.getVersion();
                if (version != null && !version.equals("1.0")) {
                    throw new XMLStreamException("XML 1.0 required");
                }

                var encoding = reader.getCharacterEncodingScheme();
                if (encoding != null && !encoding.equalsIgnoreCase("UTF-8")) {
                    throw new XMLStreamException("UTF-8 required");
                }

                return readValue(reader);
            } finally {
                reader.close();
            }
        }
    }

    private static String readValue(XMLStreamReader reader) throws XMLStreamException {
        if (reader.next() != XMLStreamConstants.START_ELEMENT || !ROOT.equals(reader.getName())
                || reader.getAttributeCount() != 0 || reader.getNamespaceCount() != 0) {
            throw new XMLStreamException("Expected a value element");
        }

        var text = reader.getElementText();
        if (reader.next() != XMLStreamConstants.END_DOCUMENT) {
            throw new XMLStreamException("Unexpected trailing content");
        }

        return text;
    }

    private static void write(String value, OutputStream output) throws Exception {
        var writer = new OutputStreamWriter(output, StandardCharsets.UTF_8);
        writer.write("<value>");

        int start = 0;
        for (int offset = 0; offset < value.length();) {
            int codePoint = value.codePointAt(offset);
            if (!isXmlCharacter(codePoint)) {
                throw new IllegalArgumentException("Invalid XML character");
            }

            var escape = switch (codePoint) {
                case '&' -> "&amp;";
                case '<' -> "&lt;";
                case '>' -> "&gt;";
                case '\r' -> "&#13;";
                default -> null;
            };

            if (escape != null) {
                writer.write(value, start, offset - start);
                writer.write(escape);
                start = offset + 1;
            }

            offset += Character.charCount(codePoint);
        }

        writer.write(value, start, value.length() - start);
        writer.write("</value>");
        writer.flush();
    }

    private static boolean isXmlCharacter(int codePoint) {
        return codePoint == 0x9 || codePoint == 0xa || codePoint == 0xd
                || codePoint >= 0x20 && codePoint <= 0xd7ff
                || codePoint >= 0xe000 && codePoint <= 0xfffd
                || codePoint >= 0x10000 && codePoint <= 0x10ffff;
    }
}

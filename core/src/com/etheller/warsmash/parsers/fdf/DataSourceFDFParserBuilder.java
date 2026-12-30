package com.etheller.warsmash.parsers.fdf;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

import org.antlr.v4.runtime.BaseErrorListener;
import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.RecognitionException;
import org.antlr.v4.runtime.Recognizer;

import com.etheller.warsmash.datasources.DataSource;
import com.etheller.warsmash.fdfparser.FDFLexer;
import com.etheller.warsmash.fdfparser.FDFParser;
import com.etheller.warsmash.fdfparser.FDFParserBuilder;

public class DataSourceFDFParserBuilder implements FDFParserBuilder {
	private final DataSource dataSource;

	public DataSourceFDFParserBuilder(final DataSource dataSource) {
		this.dataSource = dataSource;
	}

	@Override
	public FDFParser build(final String path) {
		FDFLexer lexer;
		try (InputStream stream = this.dataSource.getResourceAsStream(path)) {
			if (stream == null) {
				throw new IllegalArgumentException("Missing FDF file: " + path);
			}
			lexer = new FDFLexer(CharStreams.fromString(readString(stream)));
		}
		catch (final IOException e) {
			throw new RuntimeException(e);
		}
		final FDFParser fdfParser = new FDFParser(new CommonTokenStream(lexer));
		final BaseErrorListener errorListener = new BaseErrorListener() {
			@Override
			public void syntaxError(final Recognizer<?, ?> recognizer, final Object offendingSymbol, final int line,
					final int charPositionInLine, final String msg, final RecognitionException e) {
				String sourceName = path;
				if (!sourceName.isEmpty()) {
					sourceName = String.format("%s:%d:%d: ", sourceName, line, charPositionInLine);
				}

				System.err.println(sourceName + "line " + line + ":" + charPositionInLine + " " + msg);
			}
		};
		fdfParser.addErrorListener(errorListener);
		return fdfParser;
	}

	private static String readString(final InputStream stream) throws IOException {
		final ByteArrayOutputStream out = new ByteArrayOutputStream();
		final byte[] buffer = new byte[4096];
		int read;
		while ((read = stream.read(buffer)) != -1) {
			out.write(buffer, 0, read);
		}
		String content = new String(out.toByteArray(), StandardCharsets.UTF_8);
		// Strip UTF-8 BOM and Blizzard's double-encoded BOM (e.g. German War3xLocal.mpq)
		while (content.startsWith("\uFEFF") || content.startsWith("\u00EF\u00BB\u00BF")) {
			content = content.startsWith("\uFEFF") ? content.substring(1) : content.substring(3);
		}
		// Normalize Blizzard's German FDF double-double-quote typo (e.g. ""'Ungepanzert' ..."")
		content = content.replaceAll("\"\"([^\"\\r\\n]+)\"\"", "\"$1\"");
		return content;
	}
}

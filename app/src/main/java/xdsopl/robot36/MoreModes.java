// SPDX-License-Identifier: GPL-2.0-or-later
package xdsopl.robot36;

import java.util.ArrayList;

/**
 * SSTV modes added for Pocket Spectra to those of the Robot36 decoder: Martin 3/4, Scottie 3/4,
 * Robot 24 Color and the Robot black-and-white modes, Wraase SC2-30/60/120, Pasokon P3/P5/P7 and the
 * MP, MR and ML modes of MMSSTV (16-bit VIS code).
 *
 * Line timings and VIS codes: M. Bruchanov OK2MNM, "Image Communication on Short Waves", chapters 4
 * and 5 (sstv-handbook.com); Pasokon: JL Barber N7CXI, "Proposal for SSTV mode specifications"
 * (Dayton 2000). Where the handbook's rounded times do not add up to its lines per minute, the
 * lines per minute hold (Wraase SC2, Robot B&W 24).
 */
final class MoreModes {
	/** First octet of a 16-bit VIS code (MMSSTV); an 8-bit code never has it, its parity is odd. */
	static final int EXTENDED_VIS = 0x23;

	private MoreModes() {}

	/** Modes whose line starts with a sync pulse of about 5 ms. */
	static void add5ms(ArrayList<Mode> modes, int rate) {
		modes.add(new Doubled(RGBModes.Martin("3", 36, 0.146432, rate)));
		modes.add(new Doubled(RGBModes.Martin("4", 32, 0.073216, rate)));
		modes.add(new Doubled(wraase("30", 51, 249.6, rate)));
		modes.add(wraase("60", 59, 249.6, rate));
		modes.add(wraase("120", 63, 126.175, rate));
		modes.add(pasokon("P3", 113, 1, rate));
	}

	/** Modes with a sync pulse of 7 to 12 ms. */
	static void add9ms(ArrayList<Mode> modes, int rate) {
		modes.add(new Doubled(RGBModes.Scottie("3", 52, 0.138240, rate)));
		modes.add(new Doubled(RGBModes.Scottie("4", 48, 0.088064, rate)));
		modes.add(new Doubled(robot24(rate)));
		// one brightness channel; of the three codes per mode (red, green, blue filter) green stands for black and white
		modes.add(new LineMode("Robot 8 B&W", 2, 160, 120, 0.0667, rate, LineMode.GRAY, 0, 0.0597));
		modes.add(new LineMode("Robot 12 B&W", 6, 160, 120, 0.1, rate, LineMode.GRAY, 0, 0.093));
		modes.add(new LineMode("Robot 24 B&W", 10, 320, 240, 0.1, rate, LineMode.GRAY, 0, 0.093));
		modes.add(new LineMode("Robot 36 B&W", 14, 320, 240, 0.15, rate, LineMode.GRAY, 0, 0.138));
		modes.add(pasokon("P5", 114, 1.5, rate));
		modes.add(pasokon("P7", 115, 2, rate));
		modes.add(mp("73", 0x25, 0.14, rate));
		modes.add(mp("115", 0x29, 0.223, rate));
		modes.add(mp("140", 0x2a, 0.27, rate));
		modes.add(mp("175", 0x2c, 0.34, rate));
		modes.add(mr("MR73", 0x45, 320, 256, 0.138, rate));
		modes.add(mr("MR90", 0x46, 320, 256, 0.171, rate));
		modes.add(mr("MR115", 0x49, 320, 256, 0.22, rate));
		modes.add(mr("MR140", 0x4a, 320, 256, 0.269, rate));
		modes.add(mr("MR175", 0x4c, 320, 256, 0.337, rate));
		modes.add(mr("ML180", 0x85, 640, 496, 0.1765, rate));
		modes.add(mr("ML240", 0x86, 640, 496, 0.2365, rate));
		modes.add(mr("ML280", 0x89, 640, 496, 0.2775, rate));
		modes.add(mr("ML320", 0x8a, 640, 496, 0.3175, rate));
	}

	/** Red, green, blue as 1:2:1 without gaps. */
	private static Mode wraase(String name, int code, double linesPerMinute, int rate) {
		double sync = 0.0055225, porch = 0.0005, line = 60 / linesPerMinute, q = (line - sync - porch) / 4;
		return new LineMode("Wraase SC2–" + name, code, 320, 256, line, rate, LineMode.RGB, porch, q, porch + q, 2 * q, porch + 3 * q, q);
	}

	/** Red, green, blue with gaps; k: length against P3. */
	private static Mode pasokon(String name, int code, double k, int rate) {
		double gap = k * 5 / 4800, ch = k * 640 / 4800, line = k * 25 / 4800 + 4 * gap + 3 * ch;
		return new LineMode("Pasokon " + name, code, 640, 496, line, rate, LineMode.RGB, gap, ch, 2 * gap + ch, ch, 3 * gap + 2 * ch, ch);
	}

	/** Robot 72 Color with shorter channels and half the lines. */
	private static Mode robot24(int rate) {
		return new LineMode("Robot 24 Color", 4, 320, 240, 0.2, rate, LineMode.YVU, 0.003, 0.088, 0.097, 0.044, 0.147, 0.044);
	}

	/** Two lines at once as in the PD modes: Y, R-Y, B-Y, Y of the next line. */
	private static Mode mp(String name, int code, double ch, int rate) {
		double p = 0.001;
		return new LineMode("MP" + name, code << 8 | EXTENDED_VIS, 320, 256, 0.009 + p + 4 * ch, rate, LineMode.YVUY, p, ch, p + ch, ch, p + 2 * ch, ch, p + 3 * ch, ch);
	}

	/** Y, R-Y, B-Y, the colours at half the time of Y; 0.1 ms after each. */
	private static Mode mr(String name, int code, int width, int height, double y, int rate) {
		double p = 0.001, g = 0.0001, c = y / 2;
		return new LineMode(name, code << 8 | EXTENDED_VIS, width, height, 0.009 + p + y + 2 * c + 3 * g, rate, LineMode.YVU, p, y, p + y + g, c, p + y + c + 2 * g, c);
	}

	/** A mode that sends every second line of the picture: each one is shown twice, which keeps the proportions. */
	private static final class Doubled extends BaseMode {
		private final Mode mode;

		Doubled(Mode mode) {
			this.mode = mode;
		}

		@Override public String getName() { return mode.getName(); }
		@Override public int getVISCode() { return mode.getVISCode(); }
		@Override public int getWidth() { return mode.getWidth(); }
		@Override public int getHeight() { return mode.getHeight(); }
		@Override public int getFirstPixelSampleIndex() { return mode.getFirstPixelSampleIndex(); }
		@Override public int getFirstSyncPulseIndex() { return mode.getFirstSyncPulseIndex(); }
		@Override public int getScanLineSamples() { return mode.getScanLineSamples(); }
		@Override public void resetState() { mode.resetState(); }

		@Override
		public boolean decodeScanLine(PixelBuffer pixelBuffer, float[] scratchBuffer, float[] scanLineBuffer, int scopeBufferWidth, int syncPulseIndex, int scanLineSamples, float frequencyOffset) {
			if (!mode.decodeScanLine(pixelBuffer, scratchBuffer, scanLineBuffer, scopeBufferWidth, syncPulseIndex, scanLineSamples, frequencyOffset))
				return false;
			System.arraycopy(pixelBuffer.pixels, 0, pixelBuffer.pixels, pixelBuffer.width, pixelBuffer.width);
			pixelBuffer.height = 2;
			return true;
		}
	}

	/** A line made of channels one after the other, each given by its begin after the sync pulse and its length. */
	private static final class LineMode extends BaseMode {
		static final int GRAY = 0, RGB = 1, YVU = 2, YVUY = 3;

		private final String name;
		private final int code, width, height, lineSamples, kind, beginSamples, endSamples, longest;
		private final int[] begin, length;
		private final ExponentialMovingAverage lowPassFilter = new ExponentialMovingAverage();

		LineMode(String name, int code, int width, int height, double lineSeconds, int rate, int kind, double... channels) {
			this.name = name;
			this.code = code;
			this.width = width;
			this.height = height;
			this.kind = kind;
			lineSamples = (int) Math.round(lineSeconds * rate);
			int n = channels.length / 2, max = 0;
			begin = new int[n];
			length = new int[n];
			beginSamples = (int) Math.round(channels[0] * rate);
			for (int i = 0; i < n; ++i) {
				begin[i] = (int) Math.round(channels[2 * i] * rate) - beginSamples;
				length[i] = (int) Math.round(channels[2 * i + 1] * rate);
				max = Math.max(max, length[i]);
			}
			longest = max;
			endSamples = beginSamples + begin[n - 1] + length[n - 1];
		}

		@Override public String getName() { return name; }
		@Override public int getVISCode() { return code; }
		@Override public int getWidth() { return width; }
		@Override public int getHeight() { return height; }
		@Override public int getFirstPixelSampleIndex() { return beginSamples; }
		@Override public int getFirstSyncPulseIndex() { return 0; }
		@Override public int getScanLineSamples() { return lineSamples; }
		@Override public void resetState() {}

		@Override
		public boolean decodeScanLine(PixelBuffer pixelBuffer, float[] scratch, float[] scanLineBuffer, int scopeBufferWidth, int syncPulseIndex, int scanLineSamples, float frequencyOffset) {
			int first = syncPulseIndex + beginSamples, count = endSamples - beginSamples;
			if (first < 0 || first + count > scanLineBuffer.length)
				return false;
			lowPassFilter.cutoff(width, 2 * longest, 2);
			lowPassFilter.reset();
			for (int i = 0; i < count; ++i)
				scratch[i] = lowPassFilter.avg(scanLineBuffer[first + i]);
			lowPassFilter.reset();
			for (int i = count - 1; i >= 0; --i)
				scratch[i] = 0.5f * (lowPassFilter.avg(scratch[i]) - frequencyOffset + 1.f);
			for (int i = 0; i < width; ++i) {
				float a = scratch[at(0, i)];
				if (kind == GRAY) {
					pixelBuffer.pixels[i] = ColorConverter.RGB(a, a, a);
					continue;
				}
				float b = scratch[at(1, i)], c = scratch[at(2, i)];
				pixelBuffer.pixels[i] = kind == RGB ? ColorConverter.RGB(a, b, c) : ColorConverter.YUV2RGB(a, c, b);
				if (kind == YVUY)
					pixelBuffer.pixels[i + width] = ColorConverter.YUV2RGB(scratch[at(3, i)], c, b);
			}
			pixelBuffer.width = width;
			pixelBuffer.height = kind == YVUY ? 2 : 1;
			return true;
		}

		private int at(int channel, int pixel) {
			return begin[channel] + (int) ((long) pixel * length[channel] / width);
		}
	}
}

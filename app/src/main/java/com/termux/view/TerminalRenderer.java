package com.termux.view;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.os.Build;

import com.termux.terminal.TerminalBitmap;
import com.termux.terminal.TerminalBuffer;
import com.termux.terminal.TerminalEmulator;
import com.termux.terminal.TerminalRow;
import com.termux.terminal.TextStyle;
import com.termux.terminal.WcWidth;

/**
 * Renderer of a {@link TerminalEmulator} into a {@link Canvas}.
 * <p/>
 * Saves font metrics, so needs to be recreated each time the typeface or font size changes.
 */
public final class TerminalRenderer {

    final int mTextSize;
    final Typeface mTypeface;
    private final Paint mTextPaint = new Paint();
    private final Paint mTuiFillPaint = new Paint();
    private final Paint mTuiStrokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final android.graphics.Path mTuiPath = new android.graphics.Path();

    /** The width of a single mono spaced character obtained by {@link Paint#measureText(String)} on a single 'X'. */
    final float mFontWidth;
    /** The {@link Paint#getFontSpacing()}. See http://www.fampennings.nl/maarten/android/08numgrid/font.png */
    final int mFontLineSpacing;
    /** The {@link Paint#ascent()}. See http://www.fampennings.nl/maarten/android/08numgrid/font.png */
    private final int mFontAscent;
    /** The {@link #mFontLineSpacing} + {@link #mFontAscent}. */
    final int mFontLineSpacingAndAscent;


    /*
     * Reusable variables are defined so that new instances are not created/calculated for
     * each cell/loop and instead setter methods can be called on a single instance before use to
     * increase performance and reduce garbage collection.
     */

    /**
     * Reusable bitmap {@link Rect} variables on which {@link Rect#set(int, int, int, int)} method
     * can be called for reuse.
     */
    private final Rect mReusableBitmapSrcRect = new Rect();
    private final RectF mReusableBitmapDestRect = new RectF();

    /**
     * Reusable bitmap {@link Paint} variable on which {@link Paint#setColor(int)} method
     * can be called for reuse.
     */
    private final Paint mReusableBitmapOverlayPaint = new Paint();
    private final float mBitmapCursorUnderlineHeight;
    private final float mBitmapCursorBarWidth;

    private final float[] asciiMeasures = new float[127];

    public TerminalRenderer(int textSize, Typeface typeface) {
        mTextSize = textSize;
        mTypeface = typeface;

        mTextPaint.setTypeface(typeface);
        mTextPaint.setAntiAlias(true);
        mTextPaint.setTextSize(textSize);

        mFontLineSpacing = (int) Math.ceil(mTextPaint.getFontSpacing());
        mFontAscent = (int) Math.ceil(mTextPaint.ascent());
        mFontLineSpacingAndAscent = mFontLineSpacing + mFontAscent;
        mFontWidth = mTextPaint.measureText("X");

        mBitmapCursorUnderlineHeight = Math.max(2.f, mFontLineSpacing / 12.f);
        mBitmapCursorBarWidth = Math.max(2.f, mFontWidth / 12.f);

        StringBuilder sb = new StringBuilder(" ");
        for (int i = 0; i < asciiMeasures.length; i++) {
            sb.setCharAt(0, (char) i);
            asciiMeasures[i] = mTextPaint.measureText(sb, 0, 1);
        }
    }

    /** Render the terminal to a canvas with at a specified row scroll, and an optional rectangular selection. */
    public final void render(TerminalEmulator mEmulator, Canvas canvas, int topRow,
                             int selectionY1, int selectionY2, int selectionX1, int selectionX2) {
        final boolean reverseVideo = mEmulator.isReverseVideo();
        final int endRow = topRow + mEmulator.mRows;
        final int columns = mEmulator.mColumns;
        final int cursorCol = mEmulator.getCursorCol();
        final int cursorRow = mEmulator.getCursorRow();
        final boolean cursorVisible = mEmulator.shouldCursorBeVisible();
        final TerminalBuffer screen = mEmulator.getScreen();
        final int[] palette = mEmulator.mColors.mCurrentColors;
        final int cursorShape = mEmulator.getCursorStyle();

        if (reverseVideo)
            canvas.drawColor(palette[TextStyle.COLOR_INDEX_FOREGROUND], PorterDuff.Mode.SRC);

        float heightOffset = mFontLineSpacingAndAscent;
        for (int row = topRow; row < endRow; row++) {
            heightOffset += mFontLineSpacing;

            final int cursorX = (row == cursorRow && cursorVisible) ? cursorCol : -1;
            int selx1 = -1, selx2 = -1;
            if (row >= selectionY1 && row <= selectionY2) {
                if (row == selectionY1) selx1 = selectionX1;
                selx2 = (row == selectionY2) ? selectionX2 : mEmulator.mColumns;
            }

            TerminalRow lineObject = screen.allocateFullLineIfNecessary(screen.externalToInternalRow(row));
            final char[] line = lineObject.mText;
            final int charsUsedInLine = lineObject.getSpaceUsed();

            long lastRunStyle = 0;
            boolean lastRunInsideCursor = false;
            boolean lastRunInsideSelection = false;
            int lastRunStartColumn = -1;
            int lastRunStartIndex = 0;
            boolean lastRunFontWidthMismatch = false;
            int currentCharIndex = 0;
            float measuredWidthForRun = 0.f;

            for (int column = 0; column < columns; ) {
                final char charAtIndex = line[currentCharIndex];
                final boolean charIsHighsurrogate = Character.isHighSurrogate(charAtIndex);
                final int charsForCodePoint = charIsHighsurrogate ? 2 : 1;
                final int codePoint = charIsHighsurrogate ? Character.toCodePoint(charAtIndex, line[currentCharIndex + 1]) : charAtIndex;
                final long style = lineObject.getStyle(column);
                if (TextStyle.isTerminalBitmap(style)) {
                    // If transitioning from text cells to bitmap, flush the pending text run
                    // for text on the left of the bitmap.
                    if (column > 0 && column != lastRunStartColumn) {
                        final int columnWidthSinceLastRun = column - lastRunStartColumn;
                        final int charsSinceLastRun = currentCharIndex - lastRunStartIndex;
                        int cursorColor = lastRunInsideCursor ? palette[TextStyle.COLOR_INDEX_CURSOR] : 0;
                        boolean invertCursorTextColor = lastRunInsideCursor && cursorShape == TerminalEmulator.TERMINAL_CURSOR_STYLE_BLOCK;
                        drawTextRun(canvas, line, palette, heightOffset, lastRunStartColumn, columnWidthSinceLastRun,
                            lastRunStartIndex, charsSinceLastRun, measuredWidthForRun,
                            cursorColor, cursorShape, lastRunStyle, reverseVideo || invertCursorTextColor || lastRunInsideSelection);
                    }

                    // Batch draw contiguous cells belonging to the same terminal bitmap row
                    // (same bitmap num and Y, and X incremented by 1) by drawing one wider src/dst
                    // rect and making a single call to `drawBitmap()` instead of one draw call
                    // per cell.
                    final int bitmapNum = TextStyle.getTerminalBitmapNum(style);
                    final int bitmapY = TextStyle.getTerminalBitmapY(style);
                    int expectedBitmapX = TextStyle.getTerminalBitmapX(style);

                    final int bitmapRunStartColumn = column;
                    int bitmapRunEndColumn = column;
                    int bitmapRunEndCharIndex = currentCharIndex;

                    while (bitmapRunEndColumn < columns) {
                        final long candidateStyle = lineObject.getStyle(bitmapRunEndColumn);
                        if (!TextStyle.isTerminalBitmap(candidateStyle)) break;
                        if (TextStyle.getTerminalBitmapNum(candidateStyle) != bitmapNum ||
                            TextStyle.getTerminalBitmapY(candidateStyle) != bitmapY ||
                            TextStyle.getTerminalBitmapX(candidateStyle) != expectedBitmapX) {
                            break;
                        }

                        bitmapRunEndCharIndex = advanceToNextCodePointIndex(line, charsUsedInLine, bitmapRunEndCharIndex);
                        bitmapRunEndColumn++;
                        expectedBitmapX++;
                    }

                    // Draw the batched bitmap slice spanning (bitmapRunStartColumn, bitmapRunEndColumn).
                    final float bitmapTop = heightOffset - mFontLineSpacing;
                    final TerminalBitmap terminalBitmap = screen.getTerminalBitmap(style);
                    final Bitmap bitmap = terminalBitmap != null ? terminalBitmap.getBitmap() : null;
                    if (bitmap != null && !bitmap.isRecycled()) {
                        screen.setSixelRect(style, terminalBitmap, mReusableBitmapSrcRect);

                        final int runColumns = bitmapRunEndColumn - bitmapRunStartColumn;
                        final int srcCellWidth = mReusableBitmapSrcRect.width();
                        mReusableBitmapSrcRect.right += (runColumns - 1) * srcCellWidth;

                        mReusableBitmapDestRect.set(
                            bitmapRunStartColumn * mFontWidth,
                            bitmapTop,
                            bitmapRunEndColumn * mFontWidth,
                            bitmapTop + mFontLineSpacing
                        );
                        canvas.drawBitmap(bitmap, mReusableBitmapSrcRect, mReusableBitmapDestRect, null);
                    }

                    // Draw selection and cursor overlays across the bitmap cells even if bitmap is unavailable.
                    drawBitmapOverlayRange(
                        canvas, palette, cursorShape, cursorX, selx1, selx2,
                        bitmapTop, bitmapRunStartColumn, bitmapRunEndColumn
                    );

                    // Reset text run state to begin after the bitmap run.
                    column = bitmapRunEndColumn;
                    currentCharIndex = bitmapRunEndCharIndex;

                    measuredWidthForRun = 0.f;
                    lastRunStyle = 0;
                    lastRunInsideCursor = false;
                    lastRunInsideSelection = false;
                    lastRunStartColumn = column;
                    lastRunStartIndex = currentCharIndex;
                    lastRunFontWidthMismatch = false;
                    continue;
                }

                final int codePointWcWidth = WcWidth.width(codePoint);
                final boolean insideCursor = (cursorX == column || (codePointWcWidth == 2 && cursorX == column + 1));
                final boolean insideSelection = column >= selx1 && column <= selx2;

                if (codePointWcWidth == 1 && isGeometricTuiGlyph(codePoint)) {
                    if (column > 0 && column != lastRunStartColumn) {
                        final int columnWidthSinceLastRun = column - lastRunStartColumn;
                        final int charsSinceLastRun = currentCharIndex - lastRunStartIndex;
                        int cursorColor = lastRunInsideCursor ? palette[TextStyle.COLOR_INDEX_CURSOR] : 0;
                        boolean invertCursorTextColor = lastRunInsideCursor && cursorShape == TerminalEmulator.TERMINAL_CURSOR_STYLE_BLOCK;
                        drawTextRun(canvas, line, palette, heightOffset, lastRunStartColumn, columnWidthSinceLastRun,
                            lastRunStartIndex, charsSinceLastRun, measuredWidthForRun,
                            cursorColor, cursorShape, lastRunStyle, reverseVideo || invertCursorTextColor || lastRunInsideSelection);
                    }
                    drawGeometricTuiGlyph(
                        canvas, palette, heightOffset, column, codePoint, style,
                        insideCursor, insideSelection, cursorShape, reverseVideo
                    );
                    column += 1;
                    currentCharIndex = advanceToNextCodePointIndex(line, charsUsedInLine, charsForCodePoint, currentCharIndex);
                    measuredWidthForRun = 0.f;
                    lastRunStyle = 0;
                    lastRunInsideCursor = false;
                    lastRunInsideSelection = false;
                    lastRunStartColumn = column;
                    lastRunStartIndex = currentCharIndex;
                    lastRunFontWidthMismatch = false;
                    continue;
                }

                // Check if the measured text width for this code point is not the same as that expected by wcwidth().
                // This could happen for some fonts which are not truly monospace, or for more exotic characters such as
                // smileys which android font renders as wide.
                // If this is detected, we draw this code point scaled to match what wcwidth() expects.
                final float measuredCodePointWidth = (codePoint < asciiMeasures.length) ? asciiMeasures[codePoint] : mTextPaint.measureText(line,
                    currentCharIndex, charsForCodePoint);
                final boolean fontWidthMismatch = Math.abs(measuredCodePointWidth / mFontWidth - codePointWcWidth) > 0.01;

                if (style != lastRunStyle || insideCursor != lastRunInsideCursor || insideSelection != lastRunInsideSelection || fontWidthMismatch || lastRunFontWidthMismatch) {
                    if (column == 0 || column == lastRunStartColumn) {
                        // Skip first column as there is nothing to draw, just record the current style.
                    } else {
                        final int columnWidthSinceLastRun = column - lastRunStartColumn;
                        final int charsSinceLastRun = currentCharIndex - lastRunStartIndex;
                        int cursorColor = lastRunInsideCursor ? palette[TextStyle.COLOR_INDEX_CURSOR] : 0;
                        boolean invertCursorTextColor = lastRunInsideCursor && cursorShape == TerminalEmulator.TERMINAL_CURSOR_STYLE_BLOCK;
                        drawTextRun(canvas, line, palette, heightOffset, lastRunStartColumn, columnWidthSinceLastRun,
                            lastRunStartIndex, charsSinceLastRun, measuredWidthForRun,
                            cursorColor, cursorShape, lastRunStyle, reverseVideo || invertCursorTextColor || lastRunInsideSelection);
                    }
                    measuredWidthForRun = 0.f;
                    lastRunStyle = style;
                    lastRunInsideCursor = insideCursor;
                    lastRunInsideSelection = insideSelection;
                    lastRunStartColumn = column;
                    lastRunStartIndex = currentCharIndex;
                    lastRunFontWidthMismatch = fontWidthMismatch;
                }
                measuredWidthForRun += measuredCodePointWidth;
                column += codePointWcWidth;
                currentCharIndex = advanceToNextCodePointIndex(line, charsUsedInLine, charsForCodePoint, currentCharIndex);
            }

            // Skip trailing text run flush if the row ended on a bitmap run.
            if (lastRunStartColumn >= columns) continue;

            final int columnWidthSinceLastRun = columns - lastRunStartColumn;
            final int charsSinceLastRun = currentCharIndex - lastRunStartIndex;
            int cursorColor = lastRunInsideCursor ? palette[TextStyle.COLOR_INDEX_CURSOR] : 0;
            boolean invertCursorTextColor = lastRunInsideCursor && cursorShape == TerminalEmulator.TERMINAL_CURSOR_STYLE_BLOCK;
            drawTextRun(canvas, line, palette, heightOffset, lastRunStartColumn, columnWidthSinceLastRun, lastRunStartIndex, charsSinceLastRun,
                measuredWidthForRun, cursorColor, cursorShape, lastRunStyle, reverseVideo || invertCursorTextColor || lastRunInsideSelection);
        }
    }

    private void drawTextRun(Canvas canvas, char[] text, int[] palette, float y, int startColumn, int runWidthColumns,
                             int startCharIndex, int runWidthChars, float mes, int cursor, int cursorStyle,
                             long textStyle, boolean reverseVideo) {
        int foreColor = TextStyle.decodeForeColor(textStyle);
        final int effect = TextStyle.decodeEffect(textStyle);
        int backColor = TextStyle.decodeBackColor(textStyle);
        final boolean bold = (effect & (TextStyle.CHARACTER_ATTRIBUTE_BOLD | TextStyle.CHARACTER_ATTRIBUTE_BLINK)) != 0;
        final boolean underline = (effect & TextStyle.CHARACTER_ATTRIBUTE_UNDERLINE) != 0;
        final boolean italic = (effect & TextStyle.CHARACTER_ATTRIBUTE_ITALIC) != 0;
        final boolean strikeThrough = (effect & TextStyle.CHARACTER_ATTRIBUTE_STRIKETHROUGH) != 0;
        final boolean dim = (effect & TextStyle.CHARACTER_ATTRIBUTE_DIM) != 0;

        if ((foreColor & 0xff000000) != 0xff000000) {
            // Let bold have bright colors if applicable (one of the first 8):
            if (bold && foreColor >= 0 && foreColor < 8) foreColor += 8;
            foreColor = palette[foreColor];
        }

        if ((backColor & 0xff000000) != 0xff000000) {
            backColor = palette[backColor];
        }

        // Reverse video here if _one and only one_ of the reverse flags are set:
        final boolean reverseVideoHere = reverseVideo ^ (effect & (TextStyle.CHARACTER_ATTRIBUTE_INVERSE)) != 0;
        if (reverseVideoHere) {
            int tmp = foreColor;
            foreColor = backColor;
            backColor = tmp;
        }

        float left = startColumn * mFontWidth;
        float right = left + runWidthColumns * mFontWidth;

        mes = mes / mFontWidth;
        boolean savedMatrix = false;
        if (Math.abs(mes - runWidthColumns) > 0.01) {
            canvas.save();
            canvas.scale(runWidthColumns / mes, 1.f);
            left *= mes / runWidthColumns;
            right *= mes / runWidthColumns;
            savedMatrix = true;
        }

        if (backColor != palette[TextStyle.COLOR_INDEX_BACKGROUND]) {
            // Only draw non-default background.
            mTextPaint.setColor(backColor);
            canvas.drawRect(left, y - mFontLineSpacingAndAscent + mFontAscent, right, y, mTextPaint);
        }

        if (cursor != 0) {
            mTextPaint.setColor(cursor);
            float cursorHeight = mFontLineSpacingAndAscent - mFontAscent;
            if (cursorStyle == TerminalEmulator.TERMINAL_CURSOR_STYLE_UNDERLINE) cursorHeight /= 4.f;
            else if (cursorStyle == TerminalEmulator.TERMINAL_CURSOR_STYLE_BAR) right -= (((right - left) * 3) / 4.f);
            canvas.drawRect(left, y - cursorHeight, right, y, mTextPaint);
        }

        if ((effect & TextStyle.CHARACTER_ATTRIBUTE_INVISIBLE) == 0) {
            if (dim) {
                int red = (0xFF & (foreColor >> 16));
                int green = (0xFF & (foreColor >> 8));
                int blue = (0xFF & foreColor);
                // Dim color handling used by libvte which in turn took it from xterm
                // (https://bug735245.bugzilla-attachments.gnome.org/attachment.cgi?id=284267):
                red = red * 2 / 3;
                green = green * 2 / 3;
                blue = blue * 2 / 3;
                foreColor = 0xFF000000 + (red << 16) + (green << 8) + blue;
            }

            mTextPaint.setFakeBoldText(bold);
            mTextPaint.setUnderlineText(underline);
            mTextPaint.setTextSkewX(italic ? -0.35f : 0.f);
            mTextPaint.setStrikeThruText(strikeThrough);
            mTextPaint.setColor(foreColor);

            // The text alignment is the default Paint.Align.LEFT.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                canvas.drawTextRun(text, startCharIndex, runWidthChars, startCharIndex, runWidthChars, left, y - mFontLineSpacingAndAscent, false, mTextPaint);
            } else {
                canvas.drawText(text, startCharIndex, runWidthChars, left, y - mFontLineSpacingAndAscent, mTextPaint);
            }
        }

        if (savedMatrix) canvas.restore();
    }


    private static int advanceToNextCodePointIndex(char[] line, int charsUsedInLine, int currentCharIndex) {
        int charsForCodePoint = Character.isHighSurrogate(line[currentCharIndex]) ? 2 : 1;
        return advanceToNextCodePointIndex(line, charsUsedInLine, charsForCodePoint, currentCharIndex);
    }

    /** Advance char index past the current code point and any trailing zero-width combining chars. */
    private static int advanceToNextCodePointIndex(char[] line, int charsUsedInLine, int charsForCodePoint, int currentCharIndex) {
        currentCharIndex += charsForCodePoint;
        while (currentCharIndex < charsUsedInLine && WcWidth.width(line, currentCharIndex) <= 0) {
            /// Eat combining chars so that they are treated as part of the last non-combining code point,
            /// instead of e.g. being considered inside the cursor in the next run.
            currentCharIndex += Character.isHighSurrogate(line[currentCharIndex]) ? 2 : 1;
        }
        return currentCharIndex;
    }


    /** Draw semi-transparent selection and cursor overlays over a contiguous range of bitmap cells. */
    private void drawBitmapOverlayRange(Canvas canvas, int[] palette, int cursorShape, int cursorX,
                                        int selx1, int selx2, float top, int startColumn, int endColumn) {
        final boolean runContainsCursor = cursorX >= startColumn && cursorX < endColumn;
        final boolean runContainsSelection = selx2 >= startColumn && selx1 < endColumn;
        if (!runContainsCursor && !runContainsSelection) return;

        final float bottom = top + mFontLineSpacing;

        // Batch contiguous selected bitmap columns into a single rectangle.
        if (runContainsSelection) {
            final int clampedSelStart = Math.max(startColumn, selx1);
            final int clampedSelEnd = Math.min(endColumn - 1, selx2);
            if (clampedSelStart <= clampedSelEnd) {
                mReusableBitmapOverlayPaint.setColor((palette[TextStyle.COLOR_INDEX_FOREGROUND] & 0x00FFFFFF) | 0x60000000);
                canvas.drawRect(
                    clampedSelStart * mFontWidth,
                    top,
                    (clampedSelEnd + 1) * mFontWidth,
                    bottom,
                    mReusableBitmapOverlayPaint
                );
            }
        }

        // Draw cursor overlay, use full-cell block if cursor overlaps an active selection.
        if (runContainsCursor) {
            final boolean cursorInsideSelection = cursorX >= selx1 && cursorX <= selx2;
            mReusableBitmapOverlayPaint.setColor((palette[TextStyle.COLOR_INDEX_CURSOR] & 0x00FFFFFF) | 0x60000000);
            final float left = cursorX * mFontWidth;
            final float right = left + mFontWidth;
            if (!cursorInsideSelection && cursorShape == TerminalEmulator.TERMINAL_CURSOR_STYLE_UNDERLINE) {
                canvas.drawRect(left, bottom - mBitmapCursorUnderlineHeight, right, bottom, mReusableBitmapOverlayPaint);
            } else if (!cursorInsideSelection && cursorShape == TerminalEmulator.TERMINAL_CURSOR_STYLE_BAR) {
                canvas.drawRect(left, top, left + mBitmapCursorBarWidth, bottom, mReusableBitmapOverlayPaint);
            } else {
                canvas.drawRect(left, top, right, bottom, mReusableBitmapOverlayPaint);
            }
        }
    }

    private static boolean isGeometricTuiGlyph(int cp) {
        return (cp >= 0x2500 && cp <= 0x259F) || (cp >= 0x2800 && cp <= 0x28FF);
    }

    private void drawGeometricTuiGlyph(
        Canvas canvas, int[] palette, float y, int column, int cp, long textStyle,
        boolean insideCursor, boolean insideSelection, int cursorStyle, boolean reverseVideo
    ) {
        int foreColor = TextStyle.decodeForeColor(textStyle);
        final int effect = TextStyle.decodeEffect(textStyle);
        int backColor = TextStyle.decodeBackColor(textStyle);
        final boolean bold = (effect & (TextStyle.CHARACTER_ATTRIBUTE_BOLD | TextStyle.CHARACTER_ATTRIBUTE_BLINK)) != 0;
        final boolean dim = (effect & TextStyle.CHARACTER_ATTRIBUTE_DIM) != 0;

        if ((foreColor & 0xff000000) != 0xff000000) {
            if (bold && foreColor >= 0 && foreColor < 8) foreColor += 8;
            foreColor = palette[foreColor];
        }
        if ((backColor & 0xff000000) != 0xff000000) {
            backColor = palette[backColor];
        }

        final boolean invertCursorTextColor = insideCursor && cursorStyle == TerminalEmulator.TERMINAL_CURSOR_STYLE_BLOCK;
        final boolean reverseVideoHere = (reverseVideo || invertCursorTextColor || insideSelection) ^ ((effect & TextStyle.CHARACTER_ATTRIBUTE_INVERSE) != 0);
        if (reverseVideoHere) {
            int tmp = foreColor;
            foreColor = backColor;
            backColor = tmp;
        }

        final float left = column * mFontWidth;
        final float right = (column + 1) * mFontWidth;
        final float bottom = y;
        final float top = y - mFontLineSpacing;

        if (backColor != palette[TextStyle.COLOR_INDEX_BACKGROUND]) {
            mTuiFillPaint.setAntiAlias(false);
            mTuiFillPaint.setStyle(Paint.Style.FILL);
            mTuiFillPaint.setColor(backColor);
            canvas.drawRect(left, top, right, bottom, mTuiFillPaint);
        }

        if (insideCursor) {
            int cursorColor = palette[TextStyle.COLOR_INDEX_CURSOR];
            mTuiFillPaint.setAntiAlias(false);
            mTuiFillPaint.setStyle(Paint.Style.FILL);
            mTuiFillPaint.setColor(cursorColor);
            float cursorTop = top;
            float cursorRight = right;
            if (cursorStyle == TerminalEmulator.TERMINAL_CURSOR_STYLE_UNDERLINE) {
                cursorTop = bottom - (mFontLineSpacing / 4.f);
            } else if (cursorStyle == TerminalEmulator.TERMINAL_CURSOR_STYLE_BAR) {
                cursorRight = left + ((right - left) / 4.f);
            }
            canvas.drawRect(left, cursorTop, cursorRight, bottom, mTuiFillPaint);
        }

        if ((effect & TextStyle.CHARACTER_ATTRIBUTE_INVISIBLE) != 0) return;

        if (dim) {
            int red = ((foreColor >> 16) & 0xFF) * 2 / 3;
            int green = ((foreColor >> 8) & 0xFF) * 2 / 3;
            int blue = (foreColor & 0xFF) * 2 / 3;
            foreColor = 0xFF000000 | (red << 16) | (green << 8) | blue;
        }

        if (cp >= 0x2800 && cp <= 0x28FF) {
            drawBrailleGlyph(canvas, left, top, right, bottom, cp - 0x2800, foreColor);
        } else if (cp >= 0x2580 && cp <= 0x259F) {
            drawBlockElementGlyph(canvas, left, top, right, bottom, cp, foreColor);
        } else {
            drawBoxDrawingGlyph(canvas, left, top, right, bottom, cp, foreColor);
        }
    }

    private void drawBrailleGlyph(Canvas canvas, float left, float top, float right, float bottom, int mask, int color) {
        if (mask == 0) return;
        final float w = right - left;
        final float h = bottom - top;
        final float cx0 = left + w * 0.30f;
        final float cx1 = left + w * 0.70f;
        final float r = Math.max(1.0f, Math.min(w * 0.14f, h * 0.085f));
        mTuiFillPaint.setAntiAlias(true);
        mTuiFillPaint.setStyle(Paint.Style.FILL);
        mTuiFillPaint.setColor(color);
        if ((mask & 0x01) != 0) canvas.drawCircle(cx0, top + h * 0.15f, r, mTuiFillPaint);
        if ((mask & 0x02) != 0) canvas.drawCircle(cx0, top + h * 0.38f, r, mTuiFillPaint);
        if ((mask & 0x04) != 0) canvas.drawCircle(cx0, top + h * 0.62f, r, mTuiFillPaint);
        if ((mask & 0x40) != 0) canvas.drawCircle(cx0, top + h * 0.85f, r, mTuiFillPaint);
        if ((mask & 0x08) != 0) canvas.drawCircle(cx1, top + h * 0.15f, r, mTuiFillPaint);
        if ((mask & 0x10) != 0) canvas.drawCircle(cx1, top + h * 0.38f, r, mTuiFillPaint);
        if ((mask & 0x20) != 0) canvas.drawCircle(cx1, top + h * 0.62f, r, mTuiFillPaint);
        if ((mask & 0x80) != 0) canvas.drawCircle(cx1, top + h * 0.85f, r, mTuiFillPaint);
    }

    private void drawBlockElementGlyph(Canvas canvas, float left, float top, float right, float bottom, int cp, int color) {
        final float w = right - left;
        final float h = bottom - top;
        final float cx = (left + right) * 0.5f;
        final float cy = (top + bottom) * 0.5f;
        mTuiFillPaint.setAntiAlias(false);
        mTuiFillPaint.setStyle(Paint.Style.FILL);
        mTuiFillPaint.setColor(color);

        if (cp == 0x2580) {
            canvas.drawRect(left, top, right, cy, mTuiFillPaint);
            return;
        }
        if (cp >= 0x2581 && cp <= 0x2588) {
            float frac = (cp - 0x2580) / 8.0f;
            canvas.drawRect(left, bottom - h * frac, right, bottom, mTuiFillPaint);
            return;
        }
        if (cp >= 0x2589 && cp <= 0x258F) {
            float frac = (8 - (cp - 0x2588)) / 8.0f;
            canvas.drawRect(left, top, left + w * frac, bottom, mTuiFillPaint);
            return;
        }
        switch (cp) {
            case 0x2590:
                canvas.drawRect(cx, top, right, bottom, mTuiFillPaint);
                break;
            case 0x2591:
            case 0x2592:
            case 0x2593: {
                int alpha = (cp == 0x2591) ? 64 : (cp == 0x2592 ? 128 : 192);
                int origAlpha = (color >>> 24) & 0xFF;
                mTuiFillPaint.setAlpha((origAlpha * alpha) / 255);
                canvas.drawRect(left, top, right, bottom, mTuiFillPaint);
                break;
            }
            case 0x2594:
                canvas.drawRect(left, top, right, top + h * 0.125f, mTuiFillPaint);
                break;
            case 0x2595:
                canvas.drawRect(right - w * 0.125f, top, right, bottom, mTuiFillPaint);
                break;
            default: {
                // Quadrants U+2596..U+259F (bits: UL=1, UR=2, LL=4, LR=8)
                int mask = 0;
                switch (cp) {
                    case 0x2596: mask = 4; break;
                    case 0x2597: mask = 8; break;
                    case 0x2598: mask = 1; break;
                    case 0x2599: mask = 1 | 4 | 8; break;
                    case 0x259A: mask = 1 | 8; break;
                    case 0x259B: mask = 1 | 2 | 4; break;
                    case 0x259C: mask = 1 | 2 | 8; break;
                    case 0x259D: mask = 2; break;
                    case 0x259E: mask = 2 | 4; break;
                    case 0x259F: mask = 2 | 4 | 8; break;
                }
                if ((mask & 1) != 0) canvas.drawRect(left, top, cx, cy, mTuiFillPaint);
                if ((mask & 2) != 0) canvas.drawRect(cx, top, right, cy, mTuiFillPaint);
                if ((mask & 4) != 0) canvas.drawRect(left, cy, cx, bottom, mTuiFillPaint);
                if ((mask & 8) != 0) canvas.drawRect(cx, cy, right, bottom, mTuiFillPaint);
                break;
            }
        }
    }

    private void drawBoxDrawingGlyph(Canvas canvas, float left, float top, float right, float bottom, int cp, int color) {
        final float w = right - left;
        final float h = bottom - top;
        final float cx = (left + right) * 0.5f;
        final float cy = (top + bottom) * 0.5f;
        final float lightW = Math.max(1.1f, Math.min(w, h) * 0.085f);
        final float heavyW = lightW * 1.95f;

        // Special non-grid-arm glyphs: dashed lines, rounded arcs, diagonals
        if ((cp >= 0x2504 && cp <= 0x250B) || (cp >= 0x254C && cp <= 0x254F)) {
            boolean horizontal = (cp == 0x2504 || cp == 0x2505 || cp == 0x2508 || cp == 0x2509 || cp == 0x254C || cp == 0x254D);
            boolean heavy = (cp == 0x2505 || cp == 0x2507 || cp == 0x2509 || cp == 0x250B || cp == 0x254D || cp == 0x254F);
            int count = (cp >= 0x254C) ? 2 : ((cp == 0x2508 || cp == 0x2509 || cp == 0x250A || cp == 0x250B) ? 4 : 3);
            float thick = heavy ? heavyW : lightW;
            mTuiFillPaint.setAntiAlias(false);
            mTuiFillPaint.setStyle(Paint.Style.FILL);
            mTuiFillPaint.setColor(color);
            if (horizontal) {
                float slot = w / count;
                float dash = slot * 0.62f;
                float pad = (slot - dash) * 0.5f;
                for (int i = 0; i < count; i++) {
                    float sx = left + i * slot + pad;
                    canvas.drawRect(sx, cy - thick * 0.5f, sx + dash, cy + thick * 0.5f, mTuiFillPaint);
                }
            } else {
                float slot = h / count;
                float dash = slot * 0.65f;
                float pad = (slot - dash) * 0.5f;
                for (int i = 0; i < count; i++) {
                    float sy = top + i * slot + pad;
                    canvas.drawRect(cx - thick * 0.5f, sy, cx + thick * 0.5f, sy + dash, mTuiFillPaint);
                }
            }
            return;
        }

        if (cp >= 0x256D && cp <= 0x2573) {
            mTuiStrokePaint.setStyle(Paint.Style.STROKE);
            mTuiStrokePaint.setColor(color);
            mTuiStrokePaint.setStrokeWidth(lightW);
            mTuiStrokePaint.setStrokeCap(Paint.Cap.BUTT);
            mTuiPath.reset();
            switch (cp) {
                case 0x256D: // ╭ bottom->cx, right->cy
                    mTuiPath.moveTo(cx, bottom);
                    mTuiPath.quadTo(cx, cy, right, cy);
                    break;
                case 0x256E: // ╮ bottom->cx, left->cy
                    mTuiPath.moveTo(cx, bottom);
                    mTuiPath.quadTo(cx, cy, left, cy);
                    break;
                case 0x256F: // ╯ top->cx, left->cy
                    mTuiPath.moveTo(cx, top);
                    mTuiPath.quadTo(cx, cy, left, cy);
                    break;
                case 0x2570: // ╰ top->cx, right->cy
                    mTuiPath.moveTo(cx, top);
                    mTuiPath.quadTo(cx, cy, right, cy);
                    break;
                case 0x2571: // ╱
                    mTuiPath.moveTo(left, bottom);
                    mTuiPath.lineTo(right, top);
                    break;
                case 0x2572: // ╲
                    mTuiPath.moveTo(left, top);
                    mTuiPath.lineTo(right, bottom);
                    break;
                case 0x2573: // ╳
                    mTuiPath.moveTo(left, bottom);
                    mTuiPath.lineTo(right, top);
                    mTuiPath.moveTo(left, top);
                    mTuiPath.lineTo(right, bottom);
                    break;
            }
            canvas.drawPath(mTuiPath, mTuiStrokePaint);
            return;
        }

        final int spec = decodeBoxSpec(cp);
        final int armL = (spec >>> 12) & 0xF;
        final int armR = (spec >>> 8) & 0xF;
        final int armU = (spec >>> 4) & 0xF;
        final int armD = spec & 0xF;
        if (armL == 0 && armR == 0 && armU == 0 && armD == 0) return;

        mTuiFillPaint.setAntiAlias(false);
        mTuiFillPaint.setStyle(Paint.Style.FILL);
        mTuiFillPaint.setColor(color);

        final float d = Math.max(1.8f, lightW * 1.45f);
        final float dblW = Math.max(1.0f, lightW * 0.85f);
        final float dblHalf = dblW * 0.5f;

        // Horizontal left/right segments when double or solid
        if (armL == 3) {
            float topEnd = (armU == 3) ? cx - d + dblHalf : (armU == 0 && armD == 3 ? cx + d + dblHalf : (armU == 0 && armD == 0 ? cx : cx + ((armU == 2 || armD == 2) ? heavyW * 0.5f : lightW * 0.5f)));
            float botEnd = (armD == 3) ? cx - d + dblHalf : (armD == 0 && armU == 3 ? cx + d + dblHalf : (armU == 0 && armD == 0 ? cx : cx + ((armU == 2 || armD == 2) ? heavyW * 0.5f : lightW * 0.5f)));
            canvas.drawRect(left, cy - d - dblHalf, topEnd, cy - d + dblHalf, mTuiFillPaint);
            canvas.drawRect(left, cy + d - dblHalf, botEnd, cy + d + dblHalf, mTuiFillPaint);
        } else if (armL > 0) {
            float thick = (armL == 2) ? heavyW : lightW;
            float ext = (armU == 3 || armD == 3) ? d + dblHalf : ((armU == 2 || armD == 2) ? heavyW * 0.5f : ((armU == 1 || armD == 1) ? lightW * 0.5f : 0f));
            canvas.drawRect(left, cy - thick * 0.5f, cx + ext, cy + thick * 0.5f, mTuiFillPaint);
        }

        if (armR == 3) {
            float topStart = (armU == 3) ? cx + d - dblHalf : (armU == 0 && armD == 3 ? cx - d - dblHalf : (armU == 0 && armD == 0 ? cx : cx - ((armU == 2 || armD == 2) ? heavyW * 0.5f : lightW * 0.5f)));
            float botStart = (armD == 3) ? cx + d - dblHalf : (armD == 0 && armU == 3 ? cx - d - dblHalf : (armU == 0 && armD == 0 ? cx : cx - ((armU == 2 || armD == 2) ? heavyW * 0.5f : lightW * 0.5f)));
            canvas.drawRect(topStart, cy - d - dblHalf, right, cy - d + dblHalf, mTuiFillPaint);
            canvas.drawRect(botStart, cy + d - dblHalf, right, cy + d + dblHalf, mTuiFillPaint);
        } else if (armR > 0) {
            float thick = (armR == 2) ? heavyW : lightW;
            float ext = (armU == 3 || armD == 3) ? d + dblHalf : ((armU == 2 || armD == 2) ? heavyW * 0.5f : ((armU == 1 || armD == 1) ? lightW * 0.5f : 0f));
            canvas.drawRect(cx - ext, cy - thick * 0.5f, right, cy + thick * 0.5f, mTuiFillPaint);
        }

        // Vertical up/down segments
        if (armU == 3) {
            float leftEnd = (armL == 3) ? cy - d + dblHalf : (armL == 0 && armR == 3 ? cy + d + dblHalf : (armL == 0 && armR == 0 ? cy : cy + ((armL == 2 || armR == 2) ? heavyW * 0.5f : lightW * 0.5f)));
            float rightEnd = (armR == 3) ? cy - d + dblHalf : (armR == 0 && armL == 3 ? cy + d + dblHalf : (armL == 0 && armR == 0 ? cy : cy + ((armL == 2 || armR == 2) ? heavyW * 0.5f : lightW * 0.5f)));
            canvas.drawRect(cx - d - dblHalf, top, cx - d + dblHalf, leftEnd, mTuiFillPaint);
            canvas.drawRect(cx + d - dblHalf, top, cx + d + dblHalf, rightEnd, mTuiFillPaint);
        } else if (armU > 0) {
            float thick = (armU == 2) ? heavyW : lightW;
            float ext = (armL == 3 || armR == 3) ? d + dblHalf : ((armL == 2 || armR == 2) ? heavyW * 0.5f : ((armL == 1 || armR == 1) ? lightW * 0.5f : 0f));
            canvas.drawRect(cx - thick * 0.5f, top, cx + thick * 0.5f, cy + ext, mTuiFillPaint);
        }

        if (armD == 3) {
            float leftStart = (armL == 3) ? cy + d - dblHalf : (armL == 0 && armR == 3 ? cy - d - dblHalf : (armL == 0 && armR == 0 ? cy : cy - ((armL == 2 || armR == 2) ? heavyW * 0.5f : lightW * 0.5f)));
            float rightStart = (armR == 3) ? cy + d - dblHalf : (armR == 0 && armL == 3 ? cy - d - dblHalf : (armL == 0 && armR == 0 ? cy : cy - ((armL == 2 || armR == 2) ? heavyW * 0.5f : lightW * 0.5f)));
            canvas.drawRect(cx - d - dblHalf, leftStart, cx - d + dblHalf, bottom, mTuiFillPaint);
            canvas.drawRect(cx + d - dblHalf, rightStart, cx + d + dblHalf, bottom, mTuiFillPaint);
        } else if (armD > 0) {
            float thick = (armD == 2) ? heavyW : lightW;
            float ext = (armL == 3 || armR == 3) ? d + dblHalf : ((armL == 2 || armR == 2) ? heavyW * 0.5f : ((armL == 1 || armR == 1) ? lightW * 0.5f : 0f));
            canvas.drawRect(cx - thick * 0.5f, cy - ext, cx + thick * 0.5f, bottom, mTuiFillPaint);
        }
    }

    private static int decodeBoxSpec(int cp) {
        switch (cp) {
            case 0x2500: return 0x1100;
            case 0x2501: return 0x2200;
            case 0x2502: return 0x0011;
            case 0x2503: return 0x0022;
            case 0x250C: return 0x0101;
            case 0x250D: return 0x0201;
            case 0x250E: return 0x0102;
            case 0x250F: return 0x0202;
            case 0x2510: return 0x1001;
            case 0x2511: return 0x2001;
            case 0x2512: return 0x1002;
            case 0x2513: return 0x2002;
            case 0x2514: return 0x0110;
            case 0x2515: return 0x0210;
            case 0x2516: return 0x0120;
            case 0x2517: return 0x0220;
            case 0x2518: return 0x1010;
            case 0x2519: return 0x2010;
            case 0x251A: return 0x1020;
            case 0x251B: return 0x2020;
            case 0x251C: return 0x0111;
            case 0x251D: return 0x0211;
            case 0x251E: return 0x0121;
            case 0x251F: return 0x0112;
            case 0x2520: return 0x0122;
            case 0x2521: return 0x0221;
            case 0x2522: return 0x0212;
            case 0x2523: return 0x0222;
            case 0x2524: return 0x1011;
            case 0x2525: return 0x2011;
            case 0x2526: return 0x1021;
            case 0x2527: return 0x1012;
            case 0x2528: return 0x1022;
            case 0x2529: return 0x2021;
            case 0x252A: return 0x2012;
            case 0x252B: return 0x2022;
            case 0x252C: return 0x1101;
            case 0x252D: return 0x2101;
            case 0x252E: return 0x1201;
            case 0x252F: return 0x2201;
            case 0x2530: return 0x1102;
            case 0x2531: return 0x2102;
            case 0x2532: return 0x1202;
            case 0x2533: return 0x2202;
            case 0x2534: return 0x1110;
            case 0x2535: return 0x2110;
            case 0x2536: return 0x1210;
            case 0x2537: return 0x2210;
            case 0x2538: return 0x1120;
            case 0x2539: return 0x2120;
            case 0x253A: return 0x1220;
            case 0x253B: return 0x2220;
            case 0x253C: return 0x1111;
            case 0x253D: return 0x2111;
            case 0x253E: return 0x1211;
            case 0x253F: return 0x2211;
            case 0x2540: return 0x1121;
            case 0x2541: return 0x1112;
            case 0x2542: return 0x1122;
            case 0x2543: return 0x2121;
            case 0x2544: return 0x1221;
            case 0x2545: return 0x2112;
            case 0x2546: return 0x1212;
            case 0x2547: return 0x2221;
            case 0x2548: return 0x2212;
            case 0x2549: return 0x2122;
            case 0x254A: return 0x1222;
            case 0x254B: return 0x2222;
            case 0x2550: return 0x3300;
            case 0x2551: return 0x0033;
            case 0x2552: return 0x0301;
            case 0x2553: return 0x0103;
            case 0x2554: return 0x0303;
            case 0x2555: return 0x3001;
            case 0x2556: return 0x1003;
            case 0x2557: return 0x3003;
            case 0x2558: return 0x0310;
            case 0x2559: return 0x0130;
            case 0x255A: return 0x0330;
            case 0x255B: return 0x3010;
            case 0x255C: return 0x1030;
            case 0x255D: return 0x3030;
            case 0x255E: return 0x0311;
            case 0x255F: return 0x0133;
            case 0x2560: return 0x0333;
            case 0x2561: return 0x3011;
            case 0x2562: return 0x1033;
            case 0x2563: return 0x3033;
            case 0x2564: return 0x3301;
            case 0x2565: return 0x1103;
            case 0x2566: return 0x3303;
            case 0x2567: return 0x3310;
            case 0x2568: return 0x1130;
            case 0x2569: return 0x3330;
            case 0x256A: return 0x3311;
            case 0x256B: return 0x1133;
            case 0x256C: return 0x3333;
            case 0x2574: return 0x1000;
            case 0x2575: return 0x0010;
            case 0x2576: return 0x0100;
            case 0x2577: return 0x0001;
            case 0x2578: return 0x2000;
            case 0x2579: return 0x0020;
            case 0x257A: return 0x0200;
            case 0x257B: return 0x0002;
            case 0x257C: return 0x1200;
            case 0x257D: return 0x0012;
            case 0x257E: return 0x2100;
            case 0x257F: return 0x0021;
            default: return 0;
        }
    }

    public float getFontWidth() {
        return mFontWidth;
    }

    public int getFontLineSpacing() {
        return mFontLineSpacing;
    }
}

package cn.icla.parser;

/** One structural text unit extracted from a document, before chunk merging. */
public final class ParsedBlock {
    private final String text;
    private final Locator locator;
    private int charStart;
    private int charEnd;

    public ParsedBlock(String text, Locator locator) {
        this.text = text;
        this.locator = locator;
    }

    public String text() {
        return text;
    }

    public Locator locator() {
        return locator;
    }

    /** 0-based code-point offset in the normalized extracted document text. */
    public int charStart() {
        return charStart;
    }

    /** 0-based exclusive code-point offset in the normalized extracted document text. */
    public int charEnd() {
        return charEnd;
    }

    void setCharRange(int start, int end) {
        this.charStart = start;
        this.charEnd = end;
    }
}

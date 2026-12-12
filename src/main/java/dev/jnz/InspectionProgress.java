package dev.jnz;

/** Called on the compiler thread between entries, outside per-class error recovery. */
@FunctionalInterface
public interface InspectionProgress {
    InspectionProgress NONE = (stage, position, total) -> {};

    void update(String stage, int position, int total);
}

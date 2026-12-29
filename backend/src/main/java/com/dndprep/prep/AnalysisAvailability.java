package com.dndprep.prep;

/** AI availability port owned by prep so analysis can reject without depending on the ai module. */
public interface AnalysisAvailability {

    boolean isAvailable();
}

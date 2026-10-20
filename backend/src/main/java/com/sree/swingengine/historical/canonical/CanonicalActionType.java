package com.sree.swingengine.historical.canonical;
import java.util.*;
public enum CanonicalActionType {
 SPLIT,REVERSE_SPLIT,BONUS,COMBINED_MECHANICAL,DIVIDEND,RIGHTS,MERGER,DEMERGER,CAPITAL_REDUCTION,NAME_OR_SYMBOL_CHANGE,AGM,INTEREST,OTHER,UNKNOWN;
 public static CanonicalActionType classify(String raw) {
 String text=raw.toUpperCase(Locale.ROOT).replaceAll("\\s+"," ");Set<CanonicalActionType> types=new HashSet<>();
 if(text.matches(".*\\b(REVERSE SPLIT|CONSOLIDATION OF SHARES)\\b.*"))types.add(REVERSE_SPLIT);
 else if(text.matches(".*\\b(SPLIT|SPLT)\\b.*"))types.add(SPLIT);
 if(text.matches(".*\\bBONUS\\b.*"))types.add(BONUS);
 if(text.matches(".*\\b(DIVIDEND|DIV)\\b.*"))types.add(DIVIDEND);
 if(text.matches(".*\\bRIGHTS?\\b.*"))types.add(RIGHTS);
 if(text.matches(".*\\bDEMERGER\\b.*"))types.add(DEMERGER);
 if(text.matches(".*\\b(MERGER|AMALGAMATION)\\b.*"))types.add(MERGER);
 if(text.contains("CAPITAL REDUCTION")||text.contains("REDUCTION OF CAPITAL"))types.add(CAPITAL_REDUCTION);
 if(text.matches(".*\\b(NAME CHANGE|SYMBOL CHANGE|CHANGE OF NAME|CHANGE OF SYMBOL)\\b.*"))types.add(NAME_OR_SYMBOL_CHANGE);
 if(text.contains("ANNUAL GENERAL MEETING")||text.matches(".*\\bAGM\\b.*"))types.add(AGM);
 if(text.matches(".*\\bINTEREST\\b.*"))types.add(INTEREST);
 if(text.contains("EXTRAORDINARY GENERAL MEETING")||text.matches(".*\\bEGM\\b.*"))types.add(OTHER);
 return types.size()==1?types.iterator().next():UNKNOWN;
 }
}

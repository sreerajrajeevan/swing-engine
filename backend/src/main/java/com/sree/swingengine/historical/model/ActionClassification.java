package com.sree.swingengine.historical.model;
import java.util.*;
public enum ActionClassification {
 SPLIT,BONUS,DIVIDEND,RIGHTS,AGM,INTEREST,OTHER,UNKNOWN;
 public static ActionClassification classify(String raw) {
  String s=raw.toUpperCase(Locale.ROOT); Set<ActionClassification> found=new HashSet<>();
  if(s.matches(".*\\b(SPLIT|SPLT)\\b.*")) found.add(SPLIT);
  if(s.matches(".*\\bBONUS\\b.*")) found.add(BONUS);
  if(s.matches(".*\\b(DIVIDEND|DIV)\\b.*")) found.add(DIVIDEND);
  if(s.matches(".*\\bRIGHTS?\\b.*")) found.add(RIGHTS);
  if(s.contains("ANNUAL GENERAL MEETING")||s.matches(".*\\bAGM\\b.*")) found.add(AGM);
  if(s.matches(".*\\bINTEREST\\b.*")) found.add(INTEREST);
  return found.size()==1?found.iterator().next():UNKNOWN;
 }
}

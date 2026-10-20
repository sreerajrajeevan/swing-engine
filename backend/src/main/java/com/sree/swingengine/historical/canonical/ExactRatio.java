package com.sree.swingengine.historical.canonical;
import java.math.*;
/** Exact arithmetic; rounding occurs only at the decimal presentation boundary. */
public record ExactRatio(BigInteger numerator, BigInteger denominator) {
 public ExactRatio { if(denominator.signum()<=0)throw new IllegalArgumentException("Nonpositive denominator"); var gcd=numerator.gcd(denominator);numerator=numerator.divide(gcd);denominator=denominator.divide(gcd); }
 public static ExactRatio of(BigDecimal n,BigDecimal d){int scale=Math.max(Math.max(n.scale(),d.scale()),0);return new ExactRatio(n.setScale(scale).unscaledValue(),d.setScale(scale).unscaledValue());}
 public ExactRatio multiply(ExactRatio other){return new ExactRatio(numerator.multiply(other.numerator),denominator.multiply(other.denominator));}
 public ExactRatio reciprocal(){return new ExactRatio(denominator,numerator);}
 public BigDecimal decimal(){return new BigDecimal(numerator).divide(new BigDecimal(denominator),MathContext.DECIMAL128);}
 public BigDecimal apply(BigDecimal value){return of(value,BigDecimal.ONE).multiply(this).decimal();}
}

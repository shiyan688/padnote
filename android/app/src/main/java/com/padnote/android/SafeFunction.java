package com.padnote.android;

/** Small bounded expression evaluator for offline paper plots. */
final class SafeFunction {
    private final String s; private int p;
    private SafeFunction(String s) { this.s=s; }
    static SafeFunction parse(String s) { if(s==null||s.length()>120) throw new IllegalArgumentException("公式长度不能超过 120 个字符"); SafeFunction f=new SafeFunction(s); f.sum(); f.ws(); if(f.p!=s.length()) throw new IllegalArgumentException("公式中有不支持的字符"); f.p=0; return f; }
    double at(double x) { p=0; double y=sum(x); ws(); if(p!=s.length()||!Double.isFinite(y)||Math.abs(y)>1e9) return Double.NaN; return y; }
    private void ws(){while(p<s.length()&&Character.isWhitespace(s.charAt(p)))p++;}
    private boolean eat(char c){ws();if(p<s.length()&&s.charAt(p)==c){p++;return true;}return false;}
    private double sum(){return sum(1);}
    private double sum(double x){double v=product(x);for(;;){if(eat('+'))v+=product(x);else if(eat('-'))v-=product(x);else return v;}}
    private double product(double x){double v=power(x);for(;;){if(eat('*'))v*=power(x);else if(eat('/')){double d=power(x);if(d==0) throw new IllegalArgumentException("公式不能除以零");v/=d;}else return v;}}
    private double power(double x){double v=atom(x);if(eat('^'))v=Math.pow(v,power(x));return v;}
    private double atom(double x){ws();if(eat('+'))return atom(x);if(eat('-'))return -atom(x);if(eat('(')){double v=sum(x);if(!eat(')'))throw new IllegalArgumentException("缺少右括号");return v;} if(p<s.length()&&(Character.isDigit(s.charAt(p))||s.charAt(p)=='.')){int a=p++;while(p<s.length()&&(Character.isDigit(s.charAt(p))||s.charAt(p)=='.'))p++;return Double.parseDouble(s.substring(a,p));} int a=p;while(p<s.length()&&Character.isLetter(s.charAt(p)))p++;String n=s.substring(a,p).toLowerCase(java.util.Locale.ROOT);if(n.equals("x"))return x;if(n.equals("pi"))return Math.PI;if(n.equals("e"))return Math.E;if(!n.isEmpty()){if(!eat('('))throw new IllegalArgumentException("函数需要括号");double v=sum(x);if(!eat(')'))throw new IllegalArgumentException("缺少右括号");switch(n){case"sin":return Math.sin(v);case"cos":return Math.cos(v);case"tan":return Math.tan(v);case"sqrt":return Math.sqrt(v);case"abs":return Math.abs(v);case"log":return Math.log(v);case"exp":return Math.exp(v);default:throw new IllegalArgumentException("不支持函数："+n);}}throw new IllegalArgumentException("公式无法解析");}
}

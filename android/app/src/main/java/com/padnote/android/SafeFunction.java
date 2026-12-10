package com.padnote.android;

import java.util.Locale;

/** Bounded offline expression parser. Parses once into a small reusable expression tree. */
final class SafeFunction {
    interface Node { double eval(double x); }
    private final Node root;
    private SafeFunction(Node root) { this.root=root; }

    static SafeFunction parse(String source) {
        if (source == null || source.length() > 120) throw new IllegalArgumentException("formula_too_long");
        String s=source.trim().replace('−','-').replace('–','-').replace("²","^2").replace("³","^3");
        if (s.matches("(?i)^y\\s*=.*")) s=s.substring(s.indexOf('=')+1).trim();
        Parser parser=new Parser(s);
        Node root=parser.expression(); parser.space();
        if (parser.pos != s.length()) throw parser.error();
        return new SafeFunction(root);
    }

    double at(double x) {
        try { double value=root.eval(x); return Double.isFinite(value)&&Math.abs(value)<=1e9?value:Double.NaN; }
        catch (ArithmeticException invalidAtPoint) { return Double.NaN; }
    }

    private static final class Parser {
        final String s; int pos;
        Parser(String s){this.s=s;}
        void space(){while(pos<s.length()&&Character.isWhitespace(s.charAt(pos)))pos++;}
        boolean eat(char c){space();if(pos<s.length()&&s.charAt(pos)==c){pos++;return true;}return false;}
        IllegalArgumentException error(){return new IllegalArgumentException("formula_invalid_at_"+pos);}
        Node expression(){Node left=term();for(;;){if(eat('+')){Node a=left,b=term();left=x->a.eval(x)+b.eval(x);}else if(eat('-')){Node a=left,b=term();left=x->a.eval(x)-b.eval(x);}else return left;}}
        Node term(){Node left=unary();for(;;){if(eat('*')){Node a=left,b=unary();left=x->a.eval(x)*b.eval(x);}else if(eat('/')){Node a=left,b=unary();left=x->{double d=b.eval(x);return d==0?Double.NaN:a.eval(x)/d;};}else return left;}}
        // Unary signs wrap powers, so -x^2 means -(x^2). Power consumes a unary RHS,
        // giving both 2^-2 and right-associative 2^3^2.
        Node unary(){if(eat('+'))return unary();if(eat('-')){Node n=unary();return x->-n.eval(x);}return power();}
        Node power(){Node base=atom();if(eat('^')){Node a=base,b=unary();return x->Math.pow(a.eval(x),b.eval(x));}return base;}
        Node atom(){
            space();if(eat('(')){Node value=expression();if(!eat(')'))throw error();return value;}
            if(pos<s.length()&&(Character.isDigit(s.charAt(pos))||s.charAt(pos)=='.')){
                int start=pos;boolean dot=false;while(pos<s.length()){char c=s.charAt(pos);if(Character.isDigit(c)){pos++;continue;}if(c=='.'&&!dot){dot=true;pos++;continue;}break;}
                try{double v=Double.parseDouble(s.substring(start,pos));return x->v;}catch(NumberFormatException bad){throw error();}
            }
            int start=pos;while(pos<s.length()&&Character.isLetter(s.charAt(pos)))pos++;
            if(start==pos)throw error();String name=s.substring(start,pos).toLowerCase(Locale.ROOT);
            if(name.equals("x"))return x->x;if(name.equals("pi"))return x->Math.PI;if(name.equals("e"))return x->Math.E;
            if(!java.util.Arrays.asList("sin","cos","tan","sqrt","abs","log","ln","exp").contains(name))throw new IllegalArgumentException("formula_unknown_function");
            if(!eat('('))throw error();Node arg=expression();if(!eat(')'))throw error();
            switch(name){case"sin":return x->Math.sin(arg.eval(x));case"cos":return x->Math.cos(arg.eval(x));case"tan":return x->Math.tan(arg.eval(x));case"sqrt":return x->Math.sqrt(arg.eval(x));case"abs":return x->Math.abs(arg.eval(x));case"log":case"ln":return x->Math.log(arg.eval(x));case"exp":return x->Math.exp(arg.eval(x));default:throw error();}
        }
    }
}

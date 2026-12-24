lexer grammar SplLexer;

// Keywords take priority over Identifier when both match the same text.
INT    : 'int';
STRUCT : 'struct';
RETURN : 'return';
IF     : 'if';
ELSE   : 'else';
WHILE  : 'while';

// Multi-character operators.
LE  : '<=';
GE  : '>=';
EQ  : '==';
NEQ : '!=';
AND : '&&';
OR  : '||';

// Single-character operators.
ASSIGN : '=';
PLUS   : '+';
MINUS  : '-';
MUL    : '*';
DIV    : '/';
MOD    : '%';
POW    : '^';
LT     : '<';
GT     : '>';
NOT    : '!';
DOT    : '.';

// Separators.
SEMI   : ';';
COMMA  : ',';
LPAREN : '(';
RPAREN : ')';
LBRACE : '{';
RBRACE : '}';
LBRACK : '[';
RBRACK : ']';

// Identifiers use A-Z, a-z, digits, and underscores, with no leading digit.
Identifier
    : [a-zA-Z_] [a-zA-Z0-9_]*
    ;

// Decimal integers; leading zeros form separate tokens.
Number
    : '0'
    | [1-9] [0-9]*
    ;

// Whitespace is discarded.
WS
    : [ \t\r\n]+ -> skip
    ;

// Line comments end at a newline or end of input.
LINE_COMMENT
    : '//' ~[\r\n]* -> skip
    ;

// Block comments end at the first */ and do not nest.
BLOCK_COMMENT
    : '/*' .*? '*/' -> skip
    ;

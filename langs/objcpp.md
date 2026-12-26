# Objective-C++

Add [Objective-C](objc.md) handlers to [C++](cpp.md). A message can supply an argument to a constructor.

Use `(fn: int [] 1)` for a C++ lambda and `(objc/block : int [] 1)` for an
Objective-C block. The two have different capture rules and calling conventions.

Protocol types work inside C++ template arguments. [Headers](header.md) inherit the same combination.

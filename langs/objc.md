# Objective-C

Add messages, classes and blocks to [C](c.md).

## Table of Contents

- [Reader forms](#reader-forms)
- [Protocols and ownership](#protocols-and-ownership)
- [Messages and selectors](#messages-and-selectors)
- [Classes](#classes)
- [Blocks, bridges and scopes](#blocks-bridges-and-scopes)

## Reader forms

`#[...]` starts a message when the first item is a receiver. A leading
keyword selects a method name instead. `@"..."` reads an Objective-C string.
See [Messages and selectors](#messages-and-selectors) for the emitted text.
Objective-C++ inherits these forms.

## Protocols and ownership

A protocol narrows an object type. ARC ownership qualifies storage or the object in a pointer slot.

```clojure input
;; input
(typedef Texture: <id MTLTexture>)
(typedef Names: (* <NSArray NSString*>))
(def :static owner: (objc/weak id))
(typedef Slot: (> Texture objc/strong *))
```

```objective-c output
// output
typedef id<MTLTexture> Texture;
typedef NSArray<NSString *> *Names;
static __weak id owner;
typedef Texture __strong *Slot;
```

## Messages and selectors

A message pairs each label with a value. A selector uses underscores to mark the same argument positions.

```clojure input expression
;; input expression
#[obj :setValue x :forKey key]
```

```objective-c output
// output
[obj setValue:x forKey:key]
```

---

```clojure input expression
;; input expression
#[:setValue _ :forKey _]
```

```objective-c output
// output
@selector(setValue:forKey:)
```

## Classes

A single definition puts the public fields in the interface and the methods in the implementation.

```clojure input
;; input
(objc/deftype Counter: NSObject [number: int]
  (count: int [] number))
```

```objective-c output
// output
@interface Counter : NSObject {
@public
  int number;
}
@end
@implementation Counter
- (int)count {
  return number;
}
@end
```

## Blocks, bridges and scopes

Use `fn` for a block in Objective-C. In Objective-C++ and headers, use
`objc/block` because `fn` declares a C++ lambda there.

These handlers also apply to [Objective-C++](objcpp.md).

```clojure input expression
;; input expression
(fn: int [] 1)
```

```objective-c output
// output
^int() {
  return 1;
}
```

---

```clojure input expression
;; input expression
(objc/bridge handle : id)
```

```objective-c output
// output
((__bridge id)handle)
```

---

```clojure input statement
;; input statement
(objc/autoreleasepool (draw))
```

```objective-c output
// output
@autoreleasepool {
  draw();
}
```

---

```clojure input statement
;; input statement
(objc/synchronized lock (draw))
```

```objective-c output
// output
@synchronized(lock) {
  draw();
}
```

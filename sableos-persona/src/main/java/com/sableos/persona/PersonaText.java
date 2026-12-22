package com.sableos.persona;

/** 人格匹配使用的大小写不敏感文本比较。 */
final class PersonaText {

  private PersonaText() {}

  static boolean equalsIgnoreCase(String left, String right) {
    return left != null
        && right != null
        && left.length() == right.length()
        && left.regionMatches(true, 0, right, 0, right.length());
  }

  static boolean containsIgnoreCase(String text, String fragment) {
    if (text == null || fragment == null) {
      return false;
    }
    int lastStart = text.length() - fragment.length();
    for (int start = 0; start <= lastStart; start++) {
      if (text.regionMatches(true, start, fragment, 0, fragment.length())) {
        return true;
      }
    }
    return false;
  }
}

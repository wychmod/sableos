package com.sableos.persona;

/** 人格库的可归因失败；{@link #code()} 是跨 REST / CLI / UI 的稳定原因码。 */
public class PersonaException extends RuntimeException {

  private final PersonaErrorCode code;

  public PersonaException(PersonaErrorCode code, String message) {
    super(message);
    this.code = code;
  }

  public PersonaException(PersonaErrorCode code, String message, Throwable cause) {
    super(message, cause);
    this.code = code;
  }

  public PersonaErrorCode code() {
    return code;
  }
}

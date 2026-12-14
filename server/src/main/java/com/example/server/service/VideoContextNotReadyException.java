package com.example.server.service;

public class VideoContextNotReadyException extends RuntimeException {

  public VideoContextNotReadyException() {
    super("Video content has not been parsed. Complete a Video Agent analysis first");
  }
}

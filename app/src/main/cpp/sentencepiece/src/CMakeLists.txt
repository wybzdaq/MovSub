# MovSub only needs the SentencePiece runtime and JNI bridge. Training tools,
# command-line programs and upstream tests are intentionally not built.

set(PROTOBUF_LITE_SRCS
  ${CMAKE_CURRENT_SOURCE_DIR}/../third_party/protobuf-lite/arena.cc
  ${CMAKE_CURRENT_SOURCE_DIR}/../third_party/protobuf-lite/arenastring.cc
  ${CMAKE_CURRENT_SOURCE_DIR}/../third_party/protobuf-lite/bytestream.cc
  ${CMAKE_CURRENT_SOURCE_DIR}/../third_party/protobuf-lite/coded_stream.cc
  ${CMAKE_CURRENT_SOURCE_DIR}/../third_party/protobuf-lite/common.cc
  ${CMAKE_CURRENT_SOURCE_DIR}/../third_party/protobuf-lite/extension_set.cc
  ${CMAKE_CURRENT_SOURCE_DIR}/../third_party/protobuf-lite/generated_enum_util.cc
  ${CMAKE_CURRENT_SOURCE_DIR}/../third_party/protobuf-lite/generated_message_table_driven_lite.cc
  ${CMAKE_CURRENT_SOURCE_DIR}/../third_party/protobuf-lite/generated_message_util.cc
  ${CMAKE_CURRENT_SOURCE_DIR}/../third_party/protobuf-lite/implicit_weak_message.cc
  ${CMAKE_CURRENT_SOURCE_DIR}/../third_party/protobuf-lite/int128.cc
  ${CMAKE_CURRENT_SOURCE_DIR}/../third_party/protobuf-lite/io_win32.cc
  ${CMAKE_CURRENT_SOURCE_DIR}/../third_party/protobuf-lite/message_lite.cc
  ${CMAKE_CURRENT_SOURCE_DIR}/../third_party/protobuf-lite/parse_context.cc
  ${CMAKE_CURRENT_SOURCE_DIR}/../third_party/protobuf-lite/repeated_field.cc
  ${CMAKE_CURRENT_SOURCE_DIR}/../third_party/protobuf-lite/status.cc
  ${CMAKE_CURRENT_SOURCE_DIR}/../third_party/protobuf-lite/statusor.cc
  ${CMAKE_CURRENT_SOURCE_DIR}/../third_party/protobuf-lite/stringpiece.cc
  ${CMAKE_CURRENT_SOURCE_DIR}/../third_party/protobuf-lite/stringprintf.cc
  ${CMAKE_CURRENT_SOURCE_DIR}/../third_party/protobuf-lite/structurally_valid.cc
  ${CMAKE_CURRENT_SOURCE_DIR}/../third_party/protobuf-lite/strutil.cc
  ${CMAKE_CURRENT_SOURCE_DIR}/../third_party/protobuf-lite/time.cc
  ${CMAKE_CURRENT_SOURCE_DIR}/../third_party/protobuf-lite/wire_format_lite.cc
  ${CMAKE_CURRENT_SOURCE_DIR}/../third_party/protobuf-lite/zero_copy_stream.cc
  ${CMAKE_CURRENT_SOURCE_DIR}/../third_party/protobuf-lite/zero_copy_stream_impl.cc
  ${CMAKE_CURRENT_SOURCE_DIR}/../third_party/protobuf-lite/zero_copy_stream_impl_lite.cc)

set(SPM_RUNTIME_SRCS
  ${PROTOBUF_LITE_SRCS}
  ${CMAKE_CURRENT_SOURCE_DIR}/../third_party/absl/flags/flag.cc
  builtin_pb/sentencepiece.pb.cc
  builtin_pb/sentencepiece_model.pb.cc
  bpe_model.cc
  char_model.cc
  error.cc
  filesystem.cc
  model_factory.cc
  model_interface.cc
  normalizer.cc
  sentencepiece_processor.cc
  unigram_model.cc
  util.cc
  word_model.cc
  SentencePieceProcessorInterface.cpp)

add_library(sentencepiece SHARED ${SPM_RUNTIME_SRCS})

target_include_directories(sentencepiece PRIVATE
  ${CMAKE_CURRENT_SOURCE_DIR}
  ${CMAKE_CURRENT_SOURCE_DIR}/builtin_pb
  ${CMAKE_CURRENT_SOURCE_DIR}/../third_party
  ${CMAKE_CURRENT_SOURCE_DIR}/../third_party/absl
  ${CMAKE_CURRENT_SOURCE_DIR}/../third_party/protobuf-lite
  ${PROJECT_BINARY_DIR})

target_compile_definitions(sentencepiece PRIVATE
  HAVE_PTHREAD=1
  _USE_INTERNAL_STRING_VIEW
  PIC)

target_compile_options(sentencepiece PRIVATE
  -O3
  -Wno-sign-compare
  -Wno-deprecated-declarations
  -Wno-misleading-indentation)

find_package(Threads REQUIRED)
find_library(ANDROID_LOG_LIBRARY log)
target_link_libraries(sentencepiece PRIVATE Threads::Threads ${ANDROID_LOG_LIBRARY})

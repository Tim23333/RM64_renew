cmake_minimum_required(VERSION 3.20)
project(rm64_papa_personal_184 LANGUAGES CXX)

include(CTest)
add_library(rm64_papa_personal_184 STATIC
    src/papa_personal_184.cpp
    src/papa_mde.cpp
    src/papa_touch_slots.cpp
    src/papa_hold_release.cpp
    src/papa_hold_path.cpp
    src/papa_note_pose.cpp
    src/papa_timeline.cpp
    src/papa_note_match.cpp
    src/papa_note_round.cpp
    src/papa_live_score.cpp
    src/papa_result_ledger.cpp
    src/papa_session.cpp
    src/papa_session_abi.cpp
    src/papa_timing_judgement.cpp
    third_party/tinyxml2/tinyxml2.cpp
)
target_compile_features(rm64_papa_personal_184 PUBLIC cxx_std_17)
target_include_directories(rm64_papa_personal_184 PUBLIC "${CMAKE_CURRENT_SOURCE_DIR}/include")
target_include_directories(rm64_papa_personal_184 PRIVATE "${CMAKE_CURRENT_SOURCE_DIR}/third_party/tinyxml2")
if(MSVC)
    target_compile_options(rm64_papa_personal_184 PRIVATE /W4)
else()
    target_compile_options(rm64_papa_personal_184 PRIVATE -Wall -Wextra -Wpedantic)
endif()

if(BUILD_TESTING)
    set(RM64_PAPA_FIXTURE_DIR "" CACHE PATH "Directory containing the three pinned PaPa 1.8.4 MDE fixtures")
    set(RM64_PAPA_HARD_FIXTURE "" CACHE FILEPATH "Pinned 1.8.4 Xiangni Hard MDE for the optional four-note-type test")

    function(papa_pinned_fixture path expected out)
        file(SHA256 "${path}" hash)
        if(NOT hash STREQUAL expected)
            message(FATAL_ERROR "PaPa fixture SHA-256 mismatch: ${path}\nExpected: ${expected}\nActual:   ${hash}")
        endif()
        set_property(DIRECTORY APPEND PROPERTY CMAKE_CONFIGURE_DEPENDS "${path}")
        set(${out} "${path}" PARENT_SCOPE)
    endfunction()

    function(papa_pinned_trace name mode chart sha256)
        add_test(NAME "${name}" COMMAND "${CMAKE_COMMAND}"
            "-DEMULATOR=$<TARGET_PROPERTY:papa_mde_test,CROSSCOMPILING_EMULATOR>"
            "-DREPLAYER=$<TARGET_FILE:papa_mde_test>" "-DMODE=${mode}" "-DTRACE_NAME=${name}"
            "-DCHART=${chart}" "-DEXPECTED_SHA256=${sha256}" "-DINPUT_PATH=${ARGN}"
            -P "${CMAKE_CURRENT_SOURCE_DIR}/tests/compare_trace_184.cmake")
        set(labels papa-184-traces)
        if(chart)
            list(APPEND labels papa-184-fixtures)
        endif()
        set_tests_properties("${name}" PROPERTIES LABELS "${labels}")
    endfunction()

    function(papa_measured_opening_trace variant mode chart sha256)
        set(name "papa_184_measured_opening_${variant}")
        if(mode STREQUAL "--auto-cadence-trace")
            string(APPEND name "_auto")
        elseif(mode STREQUAL "--dream-filtered-view-chart-commands")
            string(APPEND name "_dream")
        endif()
        add_test(NAME "${name}" COMMAND "${CMAKE_COMMAND}"
            "-DEMULATOR=$<TARGET_PROPERTY:papa_mde_test,CROSSCOMPILING_EMULATOR>"
            "-DREPLAYER=$<TARGET_FILE:papa_mde_test>" "-DMODE=${mode}" "-DTRACE_NAME=${name}"
            "-DCHART=${chart}" "-DEXPECTED_SHA256=${sha256}"
            "-DFRAME_FIXTURE=${CMAKE_CURRENT_SOURCE_DIR}/tests/measured_opening_${variant}_184.cmake"
            -P "${CMAKE_CURRENT_SOURCE_DIR}/tests/compare_measured_opening_184.cmake")
        set_tests_properties("${name}" PROPERTIES LABELS "papa-184-fixtures;papa-184-traces")
    endfunction()

    add_executable(papa_personal_184_test tests/papa_personal_184_test.cpp)
    target_link_libraries(papa_personal_184_test PRIVATE rm64_papa_personal_184)
    add_test(NAME papa_personal_184 COMMAND papa_personal_184_test)

    add_executable(papa_mde_test tests/papa_mde_test.cpp)
    target_link_libraries(papa_mde_test PRIVATE rm64_papa_personal_184)
    add_test(NAME papa_mde COMMAND papa_mde_test)
    papa_pinned_trace(papa_184_role_clock --role-revival-clock-trace ""
        0d9a4eb854f5cc84174cfdd8d4136ae08c46b6652f6e55244853e23b0864675f)

    if(RM64_PAPA_HARD_FIXTURE)
        papa_pinned_fixture("${RM64_PAPA_HARD_FIXTURE}"
            54c164b8897bffed6c31a979c27013edc9ee812a5adea4f905514353d2faafc6 papa_hard)
        add_test(NAME papa_184_hard_catalogue_rounds COMMAND papa_mde_test --hard-catalogue-rounds
            "${papa_hard}")
        add_test(NAME papa_184_link_readmission COMMAND papa_mde_test --link-readmission-trace "${papa_hard}")
        set_tests_properties(papa_184_hard_catalogue_rounds papa_184_link_readmission
            PROPERTIES LABELS "papa-184-fixtures")
        papa_pinned_trace(papa_184_hard_projected_trace --hard-projected-allcombo-trace "${papa_hard}"
            f69fbe60b1f83667d8f23316dddef276db08353cee2d3b683ffd7180a23f5087)
        papa_pinned_trace(papa_184_single_auto_hard "--single-auto-allcombo-trace;hard" "${papa_hard}"
            ec021a7b67594e7b7222bb54764dcd7df0cc187e656636375b6ecba99011876d)
        papa_pinned_trace(papa_184_short_longslide_trace --follow-native-trace "${papa_hard}"
            d91edba26a15525cef1153970215d40df01bc8b5823f1c9ecd10efdcd7b21936
            "${CMAKE_CURRENT_SOURCE_DIR}/tests/short_longslide_184.inputs")
    endif()

    add_executable(papa_contacts_test tests/papa_contacts_test.cpp tests/papa_contact_fixture.cpp)
    target_link_libraries(papa_contacts_test PRIVATE rm64_papa_personal_184)
    add_test(NAME papa_contacts COMMAND papa_contacts_test)

    if(RM64_PAPA_FIXTURE_DIR)
        papa_pinned_fixture("${RM64_PAPA_FIXTURE_DIR}/normal-184.mde"
            591d524405922a3d7fa4999dc262ce5228636a0bdd1a9e28554c3258db000ead papa_normal)
        papa_pinned_fixture("${RM64_PAPA_FIXTURE_DIR}/easy-184.mde"
            4fc53c82bd3a20cb6e4db4ee83402e46113495b68e86e474868d2dc5a5089dba papa_easy)
        papa_pinned_fixture("${RM64_PAPA_FIXTURE_DIR}/tutorial-184.mde"
            67e7a38d56cc37a8fca74b55a763735dd8b99183a698d76442d6303c8b4d5873 papa_tutorial)
        enable_language(C)
        add_executable(papa_c_consumer_test tests/papa_c_consumer_test.c)
        target_compile_features(papa_c_consumer_test PRIVATE c_std_11)
        target_link_libraries(papa_c_consumer_test PRIVATE rm64_papa_personal_184)
        add_test(NAME papa_184_c_consumer COMMAND papa_c_consumer_test "${papa_normal}")
        add_test(NAME papa_184_fifo_slot_reuse COMMAND "${CMAKE_COMMAND}"
            "-DEMULATOR=$<TARGET_PROPERTY:papa_c_consumer_test,CROSSCOMPILING_EMULATOR>"
            "-DREPLAYER=$<TARGET_FILE:papa_c_consumer_test>" "-DMODE=--slot-reuse-trace"
            "-DTRACE_NAME=papa_184_fifo_slot_reuse" "-DCHART=${papa_normal}"
            "-DEXPECTED_SHA256=1ba38a9bc112346e4d4a47fc8f940eeb9413c206f344e3a123b6affa804e5e36"
            "-DINPUT_PATH=${CMAKE_CURRENT_SOURCE_DIR}/tests/fifo_slot_reuse_184.inputs"
            -P "${CMAKE_CURRENT_SOURCE_DIR}/tests/compare_trace_184.cmake")
        set_tests_properties(papa_184_fifo_slot_reuse PROPERTIES LABELS "papa-184-fixtures;papa-184-traces")
        add_test(NAME papa_184_real_charts COMMAND papa_mde_test "${papa_normal}" "${papa_tutorial}")
        add_test(NAME papa_184_round_sequence COMMAND papa_mde_test --stock-allcombo-sequence
            "${papa_normal}" "${papa_easy}")
        add_test(NAME papa_184_single_auto_sequence COMMAND papa_mde_test --single-auto-sequence
            "${papa_normal}" "${papa_easy}")
        add_test(NAME papa_184_catalog_duration COMMAND papa_mde_test --catalog-duration-trace "${papa_normal}")
        add_test(NAME papa_184_view_cancel COMMAND papa_mde_test --session-device-view-cancel-pair "${papa_normal}")
        add_test(NAME papa_184_role_intro COMMAND papa_mde_test --role-intro-trace "${papa_normal}")
        add_test(NAME papa_184_android_lifecycle COMMAND papa_mde_test --android-lifecycle-trace
            "${papa_normal}" "${papa_tutorial}")
        set_tests_properties(papa_184_c_consumer papa_184_real_charts papa_184_round_sequence papa_184_single_auto_sequence
            papa_184_catalog_duration papa_184_view_cancel papa_184_android_lifecycle papa_184_role_intro
            PROPERTIES LABELS "papa-184-fixtures")
        papa_pinned_trace(papa_184_ordinary_opening_trace --ordinary-opening-trace "${papa_normal}"
            46c2ea0df3d1b8540e14c7743820e56e60b4b55f847c88b0ee870b8290012a3b)
        papa_pinned_trace(papa_184_captured_opening --device-captured-frame-commands "${papa_normal}"
            10220c599dd992a91b99b882df3cded28b17f142c4c1a94dfd4c38f7384c4096
            "${CMAKE_CURRENT_SOURCE_DIR}/tests/captured_opening_184.inputs")
        papa_pinned_trace(papa_184_single_auto_normal "--single-auto-allcombo-trace;normal" "${papa_normal}"
            7ad12c02f7d7eb72f864fe8bf8ea01e8b32ebaa07aff0376307d9eab7581dca4)
        papa_pinned_trace(papa_184_single_auto_easy "--single-auto-allcombo-trace;easy" "${papa_easy}"
            cf5cd76265e0b002fb73e9d0eaa786513f89f461a67c1701728ecbefc251dcb6)
        papa_pinned_trace(papa_184_catalog_finish_before_notice "--catalog-auto-trace;115;1" "${papa_normal}"
            db13f95cfd3f7ebf3b5e31ef860f8891e5bddf22e95ab87556e75f478bb464b5)
        # The 30 Hz boundary fixture spans 122 seconds at the original integer frame cadence.
        string(REPEAT "33\n33\n34\n" 1220 papa_30hz_frames)
        file(GENERATE OUTPUT "${CMAKE_CURRENT_BINARY_DIR}/papa_30hz_184.inputs" CONTENT "${papa_30hz_frames}")
        papa_pinned_trace(papa_184_auto_30hz_failure --auto-cadence-trace "${papa_normal}"
            f6624fe2302f6dea6fb9fae49d53a42f82926bb6676f80eb12f69a9b264d4dae
            "${CMAKE_CURRENT_BINARY_DIR}/papa_30hz_184.inputs")
        papa_pinned_trace(papa_184_countdown_interlocks --session-interlocks-trace "${papa_normal}"
            8c783177f3fef412bf731050c780487319e9bf947f30b4bc2aab0d64260ce5ba)
        papa_pinned_trace(papa_184_pause_continue_before_hold_up --session-device-pause-pair-late-up-trace "${papa_normal}"
            e69ba65885b8e3032701a7e2dadafa92539d842500e6ae9e9368e3d20ddfcf36)
        papa_pinned_trace(papa_184_pause_at_pair_head --session-pause-at-pair-head "${papa_normal}"
            6b07c13e99719d29070d9de17997abcc985167e7775de15d6e59304dffac7ed1)
        papa_pinned_trace(papa_184_demo_pointer_reuse_trace --demo-pointer-reuse-trace "${papa_normal}"
            4724c6b0206335ddfdb59c3c5cd6b64a276555a97753e75659adfd941975cd1d)
        papa_pinned_trace(papa_184_dual_hold_trace --hold-ownership-native-trace "${papa_normal}"
            5257c9ba12fa34b25846d319ff35f1eb910f33ca6a5433db986e890dffee2b1d
            "${CMAKE_CURRENT_SOURCE_DIR}/tests/dual_hold_184.inputs")
        papa_pinned_trace(papa_184_dual_hold_tail_trace --hold-ownership-native-trace "${papa_normal}"
            c1a4124c46fa7a0eeb7cbb93fdff3ebcd702563876b9428c1a307a9e580b2534
            "${CMAKE_CURRENT_SOURCE_DIR}/tests/dual_hold_tail_184.inputs")
        papa_pinned_trace(papa_184_dual_hold_retirement_trace --hold-ownership-native-trace "${papa_normal}"
            556d30937eb4856f601418d18e9c03cada5c102f6f2b04f49dbeddffafce6dd8
            "${CMAKE_CURRENT_SOURCE_DIR}/tests/dual_hold_retirement_184.inputs")
        papa_pinned_trace(papa_184_dual_hold_rewound_pending --hold-ownership-native-trace "${papa_normal}"
            e73b2d91ebaf0180471907e61fc6a7a54876463f75b5ddc3c493b8afa75a41a6
            "${CMAKE_CURRENT_SOURCE_DIR}/tests/dual_hold_rewound_pending_184.inputs")
        papa_pinned_trace(papa_184_dual_hold_overlapping_heads --hold-ownership-native-trace "${papa_normal}"
            234f795beab8bf965f60cd48d453a82258c256a6acb25d4fa9a4faba16beed16
            "${CMAKE_CURRENT_SOURCE_DIR}/tests/dual_hold_overlapping_heads_184.inputs")
        papa_pinned_trace(papa_184_paused_moving_feedback --paused-moving-feedback-trace "${papa_normal}"
            780b5bc942953807c375249c502243586f9f5855883c7541bae90ad90297c08e)
        papa_pinned_trace(papa_184_auto_paused_rewind --auto-paused-rewind-trace "${papa_normal}"
            4ef1fa08fb087c1cb5e137b32cbfa4165cc24940e9c0cfc807a56d04a0c6e59e)
        papa_pinned_trace(papa_184_follow_handoff_trace --follow-ownership-native-trace "${papa_normal}"
            f0dd07cb386b887577e0ea267ff40e3284d3fb11451e01df25acc3a924b2b749
            "${CMAKE_CURRENT_SOURCE_DIR}/tests/follow_handoff_184.inputs")
        papa_measured_opening_trace(hold --device-filtered-view-chart-commands "${papa_normal}"
            994b424255e784871dd5eefbc32b6b4a0f2ac973b9f71922dd6c8e36cc98d1a1)
        papa_measured_opening_trace(early --device-filtered-view-chart-commands "${papa_normal}"
            3cb2fd1594b436a346c3cab3dcf0f59082238b349f5701e62bd3b556f8a0cddb)
        papa_measured_opening_trace(timeout --device-filtered-view-chart-commands "${papa_normal}"
            f3caf784ca061b48a3e87be605ee8ffe10c4b1098d845e7db2e94901b49e606d)
        papa_measured_opening_trace(hold --auto-cadence-trace "${papa_normal}"
            d4458cd1bf27e22ebaf956c018c1b3c7325d179dfb4a1c7c29b85c58a22d1af1)
        papa_measured_opening_trace(early --dream-filtered-view-chart-commands "${papa_normal}"
            b532f1091a012599961323482142ad8d02d6debbe7dfcc4a1f48858287e9139d)
        # Tap 92 near the original role's +25 ms edge, with FIFO order held fixed.
        papa_pinned_trace(papa_184_tap92_last_amazing --device-replay-commands "${papa_normal}"
            cc4ad403076760fc70974eaa1e6e008326bd20940104bc9a2ba393b8d463453a
            "${CMAKE_CURRENT_SOURCE_DIR}/tests/tap92_last_amazing_184.inputs")
        papa_pinned_trace(papa_184_tap92_first_perfect --device-replay-commands "${papa_normal}"
            1782a4b9766a9fb9c6bf11255e249309809a9c389cf1a5dfbd7ff15437c2ead7
            "${CMAKE_CURRENT_SOURCE_DIR}/tests/tap92_first_perfect_184.inputs")
        papa_pinned_trace(papa_184_tap92_same_batch_release --device-replay-commands "${papa_normal}"
            a0ae0e213c41627f6b66ce82af73334f03cde9bf5663b4c99519247cc492596d
            "${CMAKE_CURRENT_SOURCE_DIR}/tests/tap92_same_batch_release_184.inputs")
        papa_pinned_trace(papa_184_item_confirm_before_stage --opening-receiver-trace "${papa_normal}"
            d21b06614ee19f7f8780c974fd0ec1b1a599235c03554d1cf2a35299c917fb73
            "${CMAKE_CURRENT_SOURCE_DIR}/tests/item_confirm_before_stage_184.inputs")
        papa_pinned_trace(papa_184_item_confirm_after_stage --opening-receiver-trace "${papa_normal}"
            554a9dda284813cdfec868d5dfcd4d7ddfdf39bb43189efd05daff020c15a011
            "${CMAKE_CURRENT_SOURCE_DIR}/tests/item_confirm_after_stage_184.inputs")
        papa_pinned_trace(papa_184_item_confirm_same_batch_up --opening-receiver-trace "${papa_normal}"
            8446a1d563d1ac2e3ac77414f2fed8748347d415171bdc41ad38ec2985224b84
            "${CMAKE_CURRENT_SOURCE_DIR}/tests/item_confirm_same_batch_up_184.inputs")
        papa_pinned_trace(papa_184_item_gui_second_down_first --opening-receiver-trace "${papa_normal}"
            71ad83892afe1461bc26b26709fd25ec5997ab606e70cdbdd35f3b74bdff84df
            "${CMAKE_CURRENT_SOURCE_DIR}/tests/item_gui_second_down_first_184.inputs")
        papa_pinned_trace(papa_184_item_gui_start_up_first --opening-receiver-trace "${papa_normal}"
            3b8a8fbb391c860eaf0375cfb2b86846052fc77c70d88fb678d3b1b0b6622cfa
            "${CMAKE_CURRENT_SOURCE_DIR}/tests/item_gui_start_up_first_184.inputs")
        papa_pinned_trace(papa_184_opening_negative_offset --opening-offset-trace "${papa_normal}"
            cbc0f2d844434a1080c528be3831b065efc794a2fb06f4f6cf931d91822cebf5
            "${CMAKE_CURRENT_SOURCE_DIR}/tests/opening_negative_offset_184.inputs")
        papa_pinned_trace(papa_184_opening_offset_first_frame --opening-offset-trace "${papa_normal}"
            6661681730840a61430993e8713f51cffaec872a480ca5c8a25f76ed36468d4c
            "${CMAKE_CURRENT_SOURCE_DIR}/tests/opening_offset_first_frame_184.inputs")
        papa_pinned_trace(papa_184_opening_offset_frozen_hold --opening-offset-trace "${papa_normal}"
            36e2f11b478bc29b607889f58bdfd040a91041aa31c8e1ba6e655d05afd81d73
            "${CMAKE_CURRENT_SOURCE_DIR}/tests/opening_offset_frozen_hold_184.inputs")
        papa_pinned_trace(papa_184_opening_offset_frozen_up --opening-offset-trace "${papa_normal}"
            b2bd73b4278155453987d78b5bcdd22579363484f6062bfa6fd425004a28bf41
            "${CMAKE_CURRENT_SOURCE_DIR}/tests/opening_offset_frozen_up_184.inputs")
        papa_pinned_trace(papa_184_timed_hold_active --timed-role-commands "${papa_normal}"
            e32c5bb8559eca030b867ec5b439a1ee49800d983a228d197265b84615cac377
            "${CMAKE_CURRENT_SOURCE_DIR}/tests/timed_hold_active_184.inputs")
        papa_pinned_trace(papa_184_timed_hold_expires_between --timed-role-commands "${papa_normal}"
            e433619bc2ea87a9358e9605c1115e749bdfacdc8149ec56409861f38a7e915b
            "${CMAKE_CURRENT_SOURCE_DIR}/tests/timed_hold_expires_between_184.inputs")
        papa_pinned_trace(papa_184_timed_hold_expired --timed-role-commands "${papa_normal}"
            91775b39f4ffb7d939651185e58dfb994a8a708ebef47dd6d364d6df2838178e
            "${CMAKE_CURRENT_SOURCE_DIR}/tests/timed_hold_expired_184.inputs")
        papa_pinned_trace(papa_184_timed_hold_result --timed-role-commands "${papa_normal}"
            7e059b583a648b6ba0c4157c42f6906d3ba993a11a3cba4dcea8130f97f00cc3
            "${CMAKE_CURRENT_SOURCE_DIR}/tests/timed_hold_result_184.inputs")
        papa_pinned_trace(papa_184_revive_at_expiry --revive-fifo-trace "${papa_normal}"
            a15cea6fa462d3173078cae18c0583fd2962b122bda642b321eecd95be0f3f89
            "${CMAKE_CURRENT_SOURCE_DIR}/tests/revive_at_expiry_184.inputs")
        papa_pinned_trace(papa_184_revive_after_expiry --revive-fifo-trace "${papa_normal}"
            718f01a4da10ec68b46a65422e32889b4cc38b16fa437e656089502c7c215984
            "${CMAKE_CURRENT_SOURCE_DIR}/tests/revive_after_expiry_184.inputs")
        papa_pinned_trace(papa_184_finish_life_cross --pair-failure-held-commands "${papa_normal}"
            5349826f12a5f7af936038f1f12dc122cf7db6b10e241eea792267e5412aa14a
            "${CMAKE_CURRENT_SOURCE_DIR}/tests/finish_life_cross_184.inputs")
        papa_pinned_trace(papa_184_finish_life_short --pair-failure-held-commands "${papa_normal}"
            c677624d267d2d4449a1f89caa768b7a7ea76dd30c276625e6288f90c8f7cb12
            "${CMAKE_CURRENT_SOURCE_DIR}/tests/finish_life_short_184.inputs")
    endif()
endif()

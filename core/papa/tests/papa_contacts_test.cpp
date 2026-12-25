#include "papa_contact_fixture.h"
#include "rm64/papa_session_abi.h"

#include <algorithm>
#include <cstdio>
#include <cstdlib>
#include <iostream>
#include <string_view>
#include <vector>

#define CHECK(e) do { if (!(e)) { std::fprintf(stderr, "%s:%d: %s\n", __FILE__, __LINE__, #e); std::exit(1); } } while (0)

namespace {

using namespace rm64::papa;

void lifecycle() {
    ContactBank contacts;
    constexpr auto down = ContactAction::Down;
    constexpr auto move = ContactAction::Move;
    constexpr auto up = ContactAction::Up;
    CHECK(!contacts.apply({move, 7, {100, 1, 2}}));
    CHECK(contacts.apply({down, 17, {110, 11, 12}}));
    CHECK(contacts.apply({down, 7, {110, 21, 22}}));
    CHECK(!contacts.apply({down, 17, {111, 99, 99}}));
    CHECK(contacts.active()[0].id == 17 && contacts.active()[1].id == 7);
    CHECK(contacts.apply({move, 7, {112, 31, 32}}));
    CHECK(contacts.active()[0].latest.x == 11);
    CHECK(contacts.active()[1].start.x == 21);
    CHECK(contacts.active()[1].latest.x == 31 && contacts.active()[1].latest.time_us == 112);
    CHECK(contacts.apply({up, 17, {113, 11, 12}}));
    CHECK(!contacts.apply({up, 17, {114, 11, 12}}));
    CHECK(contacts.active().size() == 1 && contacts.active()[0].id == 7);
    contacts.clear();
    CHECK(contacts.active().empty());
    CHECK(contacts.apply({down, 7, {200, 41, 42}}));
    CHECK(contacts.active()[0].start.x == 41);
}

void native_slot_lifecycle() {
    rm64_papa_touch_slots mapper{};
    CHECK(rm64_papa_touch_slots_init(&mapper) == RM64_PAPA_OK);
    const auto slot = [&](uint32_t action, int32_t id) {
        rm64_papa_input input{};
        uint32_t emitted;
        CHECK(rm64_papa_touch_slots_route(&mapper, action, id, 960, -1, &input, &emitted) == RM64_PAPA_OK);
        if (emitted) CHECK(input.action == action && input.x == 960 && input.y == -1);
        return emitted ? static_cast<int>(input.id) : -1;
    };
    CHECK(slot(RM64_PAPA_DOWN, 17) == 0);
    CHECK(slot(RM64_PAPA_DOWN, 7) == 1);
    CHECK(slot(RM64_PAPA_UP, 7) == 1);
    CHECK(slot(RM64_PAPA_UP, 17) == 0);
    CHECK(slot(RM64_PAPA_MOVE, 7) == -1);
    CHECK(slot(RM64_PAPA_DOWN, 7) == 0);
    CHECK(slot(RM64_PAPA_MOVE, 7) == 0);
    for (int index = 1; index < RM64_PAPA_TOUCH_SLOT_COUNT; ++index) {
        CHECK(slot(RM64_PAPA_DOWN, 20 + index) == index);
    }
    CHECK(slot(RM64_PAPA_DOWN, 31) == -1 && slot(RM64_PAPA_UP, 31) == -1);
    CHECK(rm64_papa_touch_slots_clear(&mapper) == RM64_PAPA_OK);
    CHECK(mapper.slots[0].pointer_id == 7 && mapper.slots[9].pointer_id == 29);
    CHECK(std::all_of(std::begin(mapper.slots), std::end(mapper.slots),
                      [](const auto& value) { return value.active == 0; }));
    CHECK(slot(RM64_PAPA_MOVE, 7) == -1 && slot(RM64_PAPA_UP, 29) == -1);
    CHECK(slot(RM64_PAPA_DOWN, 29) == 0 && slot(RM64_PAPA_MOVE, 29) == 0);
}

void android_frame_boundary() {
    rm64_papa_touch_slots mapper{};
    rm64_papa_input input{};
    uint32_t emitted;
    CHECK(rm64_papa_touch_slots_init(&mapper) == RM64_PAPA_OK);
    CHECK(rm64_papa_touch_slots_route_view(&mapper, RM64_PAPA_DOWN, 17, 1025, 522, 2772, 1280,
                                         &input, &emitted) == RM64_PAPA_OK);
    CHECK(emitted == 1 && input.id == 0 && input.x == 354 && input.y == 261);
    CHECK(rm64_papa_touch_slots_route_view(&mapper, RM64_PAPA_UP, 17, -5, -5, 2772, 1280,
                                         &input, &emitted) == RM64_PAPA_OK);
    CHECK(emitted == 1 && input.id == 0 && input.x == -1 && input.y == -2);
    CHECK(rm64_papa_touch_slots_route_view(&mapper, RM64_PAPA_DOWN, 17, 0, 0, 0, 1280,
                                         &input, &emitted) == RM64_PAPA_INVALID);
    CHECK(!mapper.slots[0].active);
    CHECK(rm64_papa_android_frame_delta(500, 509) == 9);
    CHECK(rm64_papa_android_frame_delta(509, 500) == 0);
    CHECK(rm64_papa_android_frame_delta(0xfffffffc, 4) == 8);
    CHECK(rm64_papa_android_frame_delta(0, 0x7fffffff) == 0x7fffffff);
    CHECK(rm64_papa_android_frame_delta(0, 0x80000000) == 0);
}

void android_dispatch_boundary() {
    rm64_papa_touch_dispatch dispatch{};
    const auto delivered = [&](uint32_t action, uint32_t id, int16_t x, int16_t y) {
        const rm64_papa_input input{action, id, x, y};
        uint32_t emitted;
        CHECK(rm64_papa_touch_dispatch_filter(&dispatch, &input, &emitted) == RM64_PAPA_OK);
        return emitted != 0;
    };
    CHECK(!delivered(RM64_PAPA_MOVE, 0, 0, 0));
    CHECK(delivered(RM64_PAPA_DOWN, 0, 354, 261));
    CHECK(delivered(RM64_PAPA_DOWN, 1, 611, 454));
    CHECK(!delivered(RM64_PAPA_MOVE, 0, 611, 454));
    CHECK(delivered(RM64_PAPA_MOVE, 0, 611, 453));
    CHECK(delivered(RM64_PAPA_UP, 1, 354, 261));
    CHECK(!delivered(RM64_PAPA_MOVE, 0, 611, 453));
    CHECK(delivered(RM64_PAPA_UP, 0, 611, 453));
}

void motion_event_boundary() {
    rm64_papa_touch_slots mapper{};
    CHECK(rm64_papa_touch_slots_init(&mapper) == RM64_PAPA_OK);
    const rm64_papa_view_pointer pointers[]{{17, 1025, 522}, {7, 1762, 909}};
    rm64_papa_input edges[2];
    uint32_t count;
    const auto route = [&](uint32_t action, uint32_t capacity) {
        return rm64_papa_touch_slots_route_motion_event(&mapper, action, pointers, 2, 2772, 1280,
                                                        edges, capacity, &count);
    };
    CHECK(route(0, 1) == RM64_PAPA_OK && count == 1 && edges[0].id == 0);
    CHECK(route(5 | (1 << 8), 1) == RM64_PAPA_OK && count == 1 && edges[0].id == 1);
    CHECK(route(3, 1) == RM64_PAPA_INVALID && count == 0 && mapper.slots[0].active && mapper.slots[1].active);
    CHECK(route(6 | (2 << 8), 1) == RM64_PAPA_INVALID && count == 0);
    CHECK(route(4, 0) == RM64_PAPA_OK && count == 0);
    CHECK(route(3, 2) == RM64_PAPA_OK && count == 2);
    CHECK(edges[0].action == RM64_PAPA_UP && edges[0].id == 0);
    CHECK(edges[1].action == RM64_PAPA_UP && edges[1].id == 1);
    CHECK(route(2, 2) == RM64_PAPA_OK && count == 0);
}

void motion_event_trace() {
    rm64_papa_touch_slots mapper{};
    CHECK(rm64_papa_touch_slots_init(&mapper) == RM64_PAPA_OK);
    uint32_t label, action, count;
    int32_t width, height;
    while (std::cin >> label >> action >> width >> height >> count) {
        std::vector<rm64_papa_view_pointer> pointers(count);
        for (auto& pointer : pointers) {
            CHECK(static_cast<bool>(std::cin >> pointer.pointer_id >> pointer.view_x >> pointer.view_y));
        }
        std::vector<rm64_papa_input> edges(count);
        uint32_t written;
        CHECK(rm64_papa_touch_slots_route_motion_event(&mapper, action, pointers.data(), count, width, height,
                                                      edges.data(), count, &written) == RM64_PAPA_OK);
        std::printf("%u\t%u", label, written);
        for (uint32_t i = 0; i < written; ++i) {
            std::printf("\t%u\t%u\t%d\t%d", edges[i].action, edges[i].id, edges[i].x, edges[i].y);
        }
        std::putchar('\n');
    }
    CHECK(std::cin.eof());
}

void slot_trace(bool from_view) {
    rm64_papa_touch_slots mapper{};
    int previous_case = -1, label;
    uint32_t action;
    int32_t physical_id, x, y;
    while (std::cin >> label >> action >> physical_id >> x >> y) {
        if (label != previous_case) {
            CHECK(rm64_papa_touch_slots_init(&mapper) == RM64_PAPA_OK);
            previous_case = label;
        }
        rm64_papa_input input{};
        uint32_t emitted;
        if (from_view) {
            int32_t width, height;
            CHECK(static_cast<bool>(std::cin >> width >> height));
            CHECK(rm64_papa_touch_slots_route_view(&mapper, action, physical_id, x, y, width, height,
                                                 &input, &emitted) == RM64_PAPA_OK);
        } else {
            CHECK(rm64_papa_touch_slots_route(&mapper, action, physical_id, static_cast<int16_t>(x),
                                            static_cast<int16_t>(y), &input, &emitted) == RM64_PAPA_OK);
        }
        if (emitted) {
            std::printf("%d\t%u\t%u\t%d\t%d\n", label, input.action, input.id, input.x, input.y);
        } else {
            std::printf("%d\t-\n", label);
        }
    }
    CHECK(std::cin.eof());
}

void frame_delta_trace() {
    uint32_t previous, current;
    while (std::cin >> previous >> current) {
        std::printf("%d\n", rm64_papa_android_frame_delta(previous, current));
    }
    CHECK(std::cin.eof());
}

void dispatch_trace() {
    rm64_papa_touch_dispatch dispatch{};
    rm64_papa_input input{};
    while (std::cin >> input.action >> input.id >> input.x >> input.y) {
        uint32_t emitted;
        CHECK(rm64_papa_touch_dispatch_filter(&dispatch, &input, &emitted) == RM64_PAPA_OK);
        std::printf("%u\n", emitted);
    }
    CHECK(std::cin.eof());
}

void dispatch_gate_trace() {
    int32_t remaining;
    while (std::cin >> remaining) {
        uint32_t may_pop;
        CHECK(rm64_papa_touch_dispatch_gate(&remaining, &may_pop) == RM64_PAPA_OK);
        std::printf("%d\t%u\n", remaining, may_pop);
    }
    CHECK(std::cin.eof());
}

void slot_clear_trace() {
    rm64_papa_touch_slots mapper{};
    CHECK(rm64_papa_touch_slots_init(&mapper) == RM64_PAPA_OK);
    std::uint32_t action;
    std::int32_t raw_id;
    while (std::cin >> action >> raw_id) {
        if (action == 0) {
            CHECK(rm64_papa_touch_slots_clear(&mapper) == RM64_PAPA_OK);
            for (const auto& slot : mapper.slots) std::printf("%d:%u ", slot.pointer_id, slot.active);
            std::putchar('\n');
            continue;
        }
        rm64_papa_input edge{};
        std::uint32_t emitted;
        CHECK(rm64_papa_touch_slots_route(&mapper, action, raw_id, 0, 0, &edge, &emitted) == RM64_PAPA_OK);
        std::printf("%d\n", emitted ? static_cast<int>(edge.id) : -1);
    }
    CHECK(std::cin.eof());
}

void replay() {
    ContactBank contacts;
    std::string action;
    ContactEvent event{};
    std::size_t count = 0;
    std::size_t pointer_count = 0;
    std::size_t peak = 0;
    std::uint64_t last_time = 0;
    while (std::cin >> action) {
        CHECK(static_cast<bool>(std::cin >> event.id >> event.sample.time_us >>
                                event.sample.x >> event.sample.y >> pointer_count));
        CHECK(event.sample.time_us >= last_time);
        last_time = event.sample.time_us;
        if (action == "down") {
            event.action = ContactAction::Down;
        } else if (action == "move") {
            event.action = ContactAction::Move;
        } else {
            CHECK(action == "up" && pointer_count > 0);
            event.action = ContactAction::Up;
        }
        CHECK(contacts.apply(event));
        const auto after = contacts.active().size();
        CHECK(after == pointer_count - (event.action == ContactAction::Up ? 1u : 0u));
        peak = std::max(peak, after);
        ++count;
        std::cout << count << ' ' << event.id;
        for (const auto& contact : contacts.active()) {
            std::cout << ' ' << contact.id;
        }
        std::cout << '\n';
    }
    CHECK(std::cin.eof() && contacts.active().empty());
    std::cout << "PASS_PAPA_CONTACTS " << count << ' ' << peak << '\n';
}

} // namespace

int main(int argc, char** argv) {
    lifecycle();
    native_slot_lifecycle();
    android_frame_boundary();
    android_dispatch_boundary();
    motion_event_boundary();
    if (argc == 2 && std::string_view(argv[1]) == "--replay") {
        replay();
    } else if (argc == 2 && std::string_view(argv[1]) == "--slot-trace") {
        slot_trace(false);
    } else if (argc == 2 && std::string_view(argv[1]) == "--view-slot-trace") {
        slot_trace(true);
    } else if (argc == 2 && std::string_view(argv[1]) == "--motion-event-trace") {
        motion_event_trace();
    } else if (argc == 2 && std::string_view(argv[1]) == "--frame-delta-trace") {
        frame_delta_trace();
    } else if (argc == 2 && std::string_view(argv[1]) == "--dispatch-trace") {
        dispatch_trace();
    } else if (argc == 2 && std::string_view(argv[1]) == "--dispatch-gate-trace") {
        dispatch_gate_trace();
    } else if (argc == 2 && std::string_view(argv[1]) == "--slot-clear-trace") {
        slot_clear_trace();
    } else {
        CHECK(argc == 1);
    }
}

#pragma once

#include "rm64/papa_contacts.h"

#include <vector>

namespace rm64::papa {
struct Contact {
    std::uint32_t id;
    ContactSample start;
    ContactSample latest;
};

// Reference tracker used by the host touch-order tests.
class ContactBank {
public:
    bool apply(const ContactEvent& event);
    void clear() { active_.clear(); }
    const std::vector<Contact>& active() const { return active_; }

private:
    std::vector<Contact> active_;
};
}

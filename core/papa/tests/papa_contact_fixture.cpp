#include "papa_contact_fixture.h"

#include <algorithm>

namespace rm64::papa {

bool ContactBank::apply(const ContactEvent& event) {
    const auto contact = std::find_if(active_.begin(), active_.end(), [&](const Contact& current) {
        return current.id == event.id;
    });
    if (event.action == ContactAction::Down) {
        if (contact != active_.end()) {
            return false;
        }
        active_.push_back({event.id, event.sample, event.sample});
        return true;
    }
    if (contact == active_.end()) {
        return false;
    }
    if (event.action == ContactAction::Move) {
        contact->latest = event.sample;
    } else {
        active_.erase(contact);
    }
    return true;
}

} // namespace rm64::papa

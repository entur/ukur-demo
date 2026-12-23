/*
 * Licensed under the EUPL, Version 1.2 or – as soon they will be approved by
 * the European Commission - subsequent versions of the EUPL (the "Licence");
 * You may not use this work except in compliance with the Licence.
 * You may obtain a copy of the Licence at:
 *
 *  https://joinup.ec.europa.eu/software/page/eupl
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the Licence is distributed on an "AS IS" basis,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the Licence for the specific language governing permissions and
 * limitations under the Licence.
 */

package org.entur.demo.ukur.web;

import org.entur.demo.ukur.entities.Subscription;
import org.entur.demo.ukur.services.MessageService;
import org.entur.demo.ukur.services.SubscriptionService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;

import jakarta.servlet.http.HttpServletRequest;

import static org.entur.demo.ukur.services.MessageService.MAX_SIZE_PER_SUBSCRIPTION;

@Controller
public class MessageController {

    private final SubscriptionService subscriptionService;
    private final MessageService messageService;

    @Autowired
    public MessageController(SubscriptionService subscriptionService, MessageService messageService) {
        this.subscriptionService = subscriptionService;
        this.messageService = messageService;
    }

    @RequestMapping(value = "messages", params = {"id"})
    public String listMessages(Model model, HttpServletRequest req) {
        return showMessages(model, req, "messages");
    }

    @RequestMapping(value = "messages", method = RequestMethod.POST, params = {"delete", "id"})
    public String removeMessages(HttpServletRequest req) {
        messageService.removeMessages(req.getParameter("id"));
        return "redirect:messages?id=" + req.getParameter("id");
    }

    @RequestMapping(value = "/modern/messages", params = {"id"})
    public String listModernMessages(Model model, HttpServletRequest req) {
        return showMessages(model, req, "modern/messages");
    }

    @RequestMapping(value = "/modern/messages", method = RequestMethod.POST, params = {"delete", "id"})
    public String removeModernMessages(HttpServletRequest req) {
        messageService.removeMessages(req.getParameter("id"));
        return "redirect:messages?id=" + req.getParameter("id");
    }

    private String showMessages(Model model, HttpServletRequest req, String viewName) {
        String id = req.getParameter("id");
        Subscription subscription = subscriptionService.get(id);
        model.addAttribute("subscription", subscription);
        model.addAttribute("messages", messageService.getMessages(id));
        model.addAttribute("last", messageService.getLastMessageReceived(id));
        model.addAttribute("MAX", MAX_SIZE_PER_SUBSCRIPTION);
        return viewName;
    }
}